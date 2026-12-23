package me.neznamy.tab.shared.features.proxy;

import com.google.common.io.ByteArrayDataInput;
import com.google.common.io.ByteArrayDataOutput;
import com.google.common.io.ByteStreams;
import lombok.Getter;
import me.neznamy.tab.shared.TAB;
import me.neznamy.tab.shared.TabConstants.CpuUsageCategory;
import me.neznamy.tab.shared.cpu.TimedCaughtTask;
import me.neznamy.tab.shared.data.Server;
import me.neznamy.tab.shared.features.proxy.message.*;
import me.neznamy.tab.shared.features.types.*;
import me.neznamy.tab.shared.platform.TabPlayer;
import org.jetbrains.annotations.NotNull;

import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/**
 * Feature synchronizing player display data between
 * multiple servers connected with a proxy messenger.
 */
@SuppressWarnings("UnstableApiUsage")
@Getter
public abstract class ProxySupport extends TabFeature implements JoinListener, QuitListener,
        Loadable, UnLoadable, ServerSwitchListener,
        VanishListener {

    /** Name of the messaging channel */
    @NotNull
    private final String channelName;

    /** Proxy players on other proxies by their UUID */
    @NotNull protected final Map<UUID, ProxyPlayer> proxyPlayers = new ConcurrentHashMap<>();

    /** Queued data of players on other proxies by their UUID */
    @NotNull private final Map<UUID, QueuedData> queuedData = new ConcurrentHashMap<>();

    /** UUID of this proxy to ignore messages coming from the same proxy */
    @NotNull private final UUID proxy = UUID.randomUUID();

    @NotNull private final Map<String, Function<ByteArrayDataInput, ProxyMessage>> stringToClass = new HashMap<>();
    @NotNull private final Map<Class<? extends ProxyMessage>, String> classToString = new HashMap<>();

    /** ID generator for messages requiring an ID */
    private final AtomicLong idCounter = new AtomicLong(0);

    /** Minimum delay between requests for players of the same proxy */
    private static final int REQUEST_COOLDOWN_MILLIS = 5000;

    /** Time when the last message from each of the other proxies was received */
    @NotNull private final Map<String, Long> lastMessages = new ConcurrentHashMap<>();

    /** Time when players of each of the other proxies were last requested */
    @NotNull private final Map<String, Long> lastRequests = new ConcurrentHashMap<>();

    protected ProxySupport(@NotNull String channelName) {
        this.channelName = channelName;
        registerMessage(Load.class, Load::new);
        registerMessage(LoadRequest.class, in -> new LoadRequest());
        registerMessage(PlayerJoin.class, PlayerJoin::new);
        registerMessage(PlayerQuit.class, PlayerQuit::new);
        registerMessage(PlayerSync.class, PlayerSync::new);
        registerMessage(PlayerSyncRequest.class, PlayerSyncRequest::new);
        registerMessage(ProxyQuit.class, in -> new ProxyQuit());
        registerMessage(ServerSwitch.class, ServerSwitch::new);
        registerMessage(UpdateVanishStatus.class, UpdateVanishStatus::new);
        TAB.getInstance().debug("[Proxy Support] Using channel name: " + channelName);
    }

    @NotNull
    @Override
    public String getFeatureName() {
        return "ProxySupport";
    }

    /**
     * Processes incoming proxy message
     *
     * @param   msg
     *          json message to process
     */
    public synchronized void processMessage(@NotNull String msg) {
        ByteArrayDataInput in = ByteStreams.newDataInput(Base64.getDecoder().decode(msg));
        String proxy = in.readUTF();
        if (proxy.equals(this.proxy.toString())) return; // Message coming from current proxy
        lastMessages.put(proxy, currentTimeMillis());
        String action = in.readUTF();
        Function<ByteArrayDataInput, ProxyMessage> function = stringToClass.get(action);
        if (function == null) {
            TAB.getInstance().getErrorManager().unknownProxyMessage(action);
            return;
        }
        ProxyMessage proxyMessage;
        try {
            proxyMessage = function.apply(in);
            proxyMessage.setSender(proxy);
            TAB.getInstance().debug("[Proxy Support] Decoded message " + proxyMessage);
        } catch (Exception e) {
            TAB.getInstance().getErrorManager().printError("Failed to decode proxy message \"" + new String(Base64.getDecoder().decode(msg)) + "\" ", e);
            return;
        }

        // Queue the task to make sure it does not execute before plugin fully loads, causing NPE
        TAB.getInstance().getCpu().runMeasuredTask(getFeatureName(), CpuUsageCategory.PROXY_MESSAGE, () -> {
            if (proxyMessage.getCustomThread() != null) {
                proxyMessage.getCustomThread().execute(new TimedCaughtTask(TAB.getInstance().getCpu(), () -> proxyMessage.process(this), getFeatureName(), CpuUsageCategory.PROXY_MESSAGE));
            } else {
                proxyMessage.process(this);
            }
        });
    }

    /**
     * Sends message to all proxies
     *
     * @param   message
     *          message to send
     */
    public abstract void sendMessage(@NotNull String message);

    /**
     * Registers event and proxy message listeners
     */
    public abstract void register();

    /**
     * Unregisters event and proxy message listeners
     */
    public abstract void unregister();

    @Override
    public void load() {
        register();
        for (TabPlayer p : TAB.getInstance().getOnlinePlayers()) onJoin(p);
        sendMessage(new LoadRequest());

        ProxySupportConfiguration config = TAB.getInstance().getConfiguration().getConfig().getProxySupport();
        repeatTask(this::sendPlayers, config.getSyncInterval() * 1000);
        repeatTask(() -> removeTimedOutProxies(config.getSyncTimeout() * 1000L), 1000);
    }

    private void repeatTask(@NotNull Runnable task, int intervalMillis) {
        TAB.getInstance().getCpu().getProcessingThread().repeatTask(
                new TimedCaughtTask(TAB.getInstance().getCpu(), task, getFeatureName(), CpuUsageCategory.PROXY_MESSAGE), intervalMillis);
    }

    private void sendPlayers() {
        refreshIdCounter();
        sendMessage(new PlayerSync(TAB.getInstance().getOnlinePlayers()));
    }

    /**
     * Makes sure IDs keep growing even if player's next update comes from another proxy or from this proxy after
     * a restart. Otherwise, their data would be considered older than what the other proxies already have.
     */
    private void refreshIdCounter() {
        idCounter.accumulateAndGet(System.currentTimeMillis() * 1000, Math::max);
    }

    /**
     * Returns current monotonic time in milliseconds.
     *
     * @return  current monotonic time in milliseconds
     */
    protected long currentTimeMillis() {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
    }

    private void removeTimedOutProxies(long timeoutMillis) {
        long now = currentTimeMillis();
        lastMessages.values().removeIf(time -> now - time > timeoutMillis);
        lastRequests.keySet().retainAll(lastMessages.keySet());
        for (ProxyPlayer player : proxyPlayers.values()) {
            if (!lastMessages.containsKey(player.getProxy())) {
                TAB.getInstance().debug("[Proxy Support] Removing " + player.getName() + ", because their proxy stopped responding");
                removePlayer(player);
            }
        }
    }

    /**
     * Removes all players connected to specified proxy.
     *
     * @param   proxy
     *          ID of proxy that is no longer running
     */
    public void removeProxy(@NotNull String proxy) {
        lastMessages.remove(proxy);
        lastRequests.remove(proxy);
        for (ProxyPlayer player : proxyPlayers.values()) {
            if (player.getProxy().equals(proxy)) removePlayer(player);
        }
    }

    /**
     * Removes player who is no longer connected to another proxy.
     *
     * @param   player
     *          Player to remove
     */
    public void removePlayer(@NotNull ProxyPlayer player) {
        TAB.getInstance().getFeatureManager().onQuit(player);
        proxyPlayers.remove(player.getUniqueId());
    }

    /**
     * Requests all players from specified proxy, unless they were already requested recently.
     *
     * @param   proxy
     *          ID of proxy to request players from
     */
    public void requestPlayers(@NotNull String proxy) {
        long now = currentTimeMillis();
        Long lastRequest = lastRequests.get(proxy);
        if (lastRequest != null && now - lastRequest < REQUEST_COOLDOWN_MILLIS) return;
        lastRequests.put(proxy, now);
        sendMessage(new PlayerSyncRequest(proxy));
    }

    @Override
    public void unload() {
        sendMessage(new ProxyQuit());
        unregister();
    }

    @Override
    public void onJoin(@NotNull TabPlayer p) {
        refreshIdCounter();
        sendMessage(new PlayerJoin(p));
    }

    @Override
    public void onServerChange(@NotNull TabPlayer p, @NotNull Server from, @NotNull Server to) {
        sendMessage(new ServerSwitch(p.getUniqueId(), to));
    }

    @Override
    public void onQuit(@NotNull TabPlayer p) {
        sendMessage(new PlayerQuit(p.getUniqueId()));
    }

    /**
     * Sends message to other proxies.
     *
     * @param   message
     *          Message to send
     */
    public void sendMessage(@NotNull ProxyMessage message) {
        ByteArrayDataOutput out = ByteStreams.newDataOutput();
        out.writeUTF(proxy.toString());
        out.writeUTF(classToString.get(message.getClass()));
        TAB.getInstance().debug("[Proxy Support] Encoding message " + message);
        message.write(out);
        sendMessage(Base64.getEncoder().encodeToString(out.toByteArray()));
    }

    /**
     * Registers proxy message.
     *
     * @param   clazz
     *          Message class
     * @param   function
     *          Message function
     */
    public void registerMessage(@NotNull Class<? extends ProxyMessage> clazz, @NotNull Function<ByteArrayDataInput, ProxyMessage> function) {
        stringToClass.put(clazz.getSimpleName(), function);
        classToString.put(clazz, clazz.getSimpleName());
    }

    @Override
    public void onVanishStatusChange(@NotNull TabPlayer player) {
        sendMessage(new UpdateVanishStatus(player.getUniqueId(), player.isVanished()));
    }
}