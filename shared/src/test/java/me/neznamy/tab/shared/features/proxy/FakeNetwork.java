package me.neznamy.tab.shared.features.proxy;

import me.neznamy.tab.shared.TAB;
import me.neznamy.tab.shared.ErrorManager;
import me.neznamy.tab.shared.FeatureManager;
import me.neznamy.tab.shared.TabConstants;
import me.neznamy.tab.shared.config.file.ConfigurationSection;
import me.neznamy.tab.shared.cpu.CpuManager;
import me.neznamy.tab.shared.cpu.ThreadExecutor;
import me.neznamy.tab.shared.cpu.TimedCaughtTask;
import me.neznamy.tab.shared.data.DataManager;
import me.neznamy.tab.shared.data.Server;
import me.neznamy.tab.shared.features.types.ProxyFeature;
import me.neznamy.tab.shared.features.types.TabFeature;
import me.neznamy.tab.shared.platform.TabList;
import me.neznamy.tab.shared.platform.TabPlayer;
import me.neznamy.tab.shared.platform.decorators.TrackedTabList;
import org.jetbrains.annotations.NotNull;
import org.mockito.MockedStatic;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.*;
import java.util.function.Predicate;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Several proxies in one JVM, connected with an in-memory messenger and running on simulated time.
 */
class FakeNetwork implements AutoCloseable {

    /** Maximum size of a message delivery4j is able to send */
    private static final int MAX_MESSAGE_SIZE = 65535;

    private final MockedStatic<TAB> tabStatic = mockStatic(TAB.class);
    private final Queue<Runnable> deliveries = new ArrayDeque<>();
    private final List<Task> tasks = new ArrayList<>();
    private final List<FakeProxy> proxies = new ArrayList<>();
    private TAB current;
    private long time;

    /** Actions of all messages that were sent */
    final List<String> sent = new ArrayList<>();

    /** Messages matching this get lost */
    Predicate<String> lost = action -> false;

    /** Messages matching this wait until they are released */
    Predicate<String> delayed = action -> false;
    private final List<Runnable> delayedDeliveries = new ArrayList<>();

    FakeNetwork() {
        tabStatic.when(TAB::getInstance).thenAnswer(i -> current);
    }

    FakeProxy start(String... players) {
        FakeProxy proxy = new FakeProxy();
        proxy.connected = true;
        proxy.load(players);
        return proxy;
    }

    /** Starts proxy, which is not subscribed yet when it sends its load request */
    FakeProxy startSubscribingLate(String... players) {
        FakeProxy proxy = new FakeProxy();
        proxy.load(players);
        proxy.connected = true;
        return proxy;
    }

    void seconds(double seconds) {
        long end = time + (long) (seconds * 1000);
        while (true) {
            Task next = tasks.stream().filter(t -> t.time <= end).min(Comparator.comparingLong(t -> t.time)).orElse(null);
            if (next == null) break;
            tasks.remove(next);
            time = next.time;
            if (!next.proxy.running) continue;
            if (next.interval > 0) {
                next.time += next.interval;
                tasks.add(next);
            }
            next.proxy.run(next.task);
            deliver();
        }
        time = end;
    }

    void releaseDelayed() {
        delayed = action -> false;
        deliveries.addAll(delayedDeliveries);
        delayedDeliveries.clear();
        deliver();
    }

    private void deliver() {
        Runnable delivery;
        while ((delivery = deliveries.poll()) != null) delivery.run();
    }

    @Override
    public void close() {
        tabStatic.close();
    }

    private static class Task {
        FakeProxy proxy;
        Runnable task;
        long time;
        long interval;
    }

    class FakeProxy extends TabFeature implements ProxyFeature {

        final Map<UUID, TabPlayer> players = new LinkedHashMap<>();

        /** What players of this proxy see - name to server */
        final Map<String, String> displayed = new TreeMap<>();

        final TAB tab = mock(TAB.class, RETURNS_DEEP_STUBS);
        final ProxySupport support;
        boolean running = true;
        boolean connected;

        FakeProxy() {
            FakeCpu cpu = new FakeCpu(this);
            FeatureManager features = new FeatureManager();
            DataManager data = new DataManager();
            ErrorManager errors = mock(ErrorManager.class, i -> { throw new AssertionError(Arrays.toString(i.getArguments())); });
            doReturn(cpu).when(tab).getCpu();
            doReturn(features).when(tab).getFeatureManager();
            doReturn(data).when(tab).getDataManager();
            doReturn(errors).when(tab).getErrorManager();
            when(tab.getOnlinePlayers()).thenAnswer(i -> players.values().toArray(new TabPlayer[0]));
            when(tab.getPlayer(any(UUID.class))).thenAnswer(i -> players.get(i.<UUID>getArgument(0)));
            doAnswer(i -> players.put(i.<TabPlayer>getArgument(0).getUniqueId(), i.getArgument(0))).when(tab).addPlayer(any());
            doAnswer(i -> players.remove(i.<TabPlayer>getArgument(0).getUniqueId())).when(tab).removePlayer(any());

            ProxySupport[] created = new ProxySupport[1];
            run(() -> {
                // Empty config means default values
                ProxySupportConfiguration config = ProxySupportConfiguration.fromSection(
                        new ConfigurationSection("config.yml", "proxy-support", new HashMap<>()));
                doReturn(config).when(tab.getConfiguration().getConfig()).getProxySupport();
                created[0] = new FakeProxySupport(this);
                features.registerFeature(TabConstants.Feature.PROXY_SUPPORT, created[0]);
                features.registerFeature("test", this);
            });
            support = created[0];
            proxies.add(this);
        }

        void run(Runnable task) {
            TAB previous = current;
            current = tab;
            try {
                task.run();
            } finally {
                current = previous;
            }
        }

        private void load(String... names) {
            run(() -> {
                for (String name : names) {
                    TabPlayer player = createPlayer(name, "lobby");
                    players.put(player.getUniqueId(), player);
                }
                support.load();
            });
            deliver();
        }

        void join(String name, String server) {
            run(() -> tab.getFeatureManager().onJoin(createPlayer(name, server)));
            deliver();
        }

        void quit(String name) {
            run(() -> tab.getFeatureManager().onQuit(players.get(id(name))));
            deliver();
        }

        void switchServer(String name, String server) {
            run(() -> {
                TabPlayer player = players.get(id(name));
                Server from = player.server;
                player.server = Server.byName(server);
                support.onServerChange(player, from, player.server);
            });
            deliver();
        }

        void shutdown() {
            run(support::unload);
            running = false;
            connected = false;
            deliver();
        }

        void crash() {
            running = false;
            connected = false;
        }

        Set<String> sees() {
            return displayed.keySet();
        }

        private TabPlayer createPlayer(String name, String server) {
            TabPlayer player = mock(TabPlayer.class);
            TrackedTabList<?> tabList = mock(TrackedTabList.class);
            // Size of a real skin with cape
            when(tabList.getSkin()).thenReturn(new TabList.Skin(String.join("", Collections.nCopies(700, "x")), String.join("", Collections.nCopies(684, "y"))));
            when(player.getUniqueId()).thenReturn(id(name));
            when(player.getTablistId()).thenReturn(id(name));
            when(player.getName()).thenReturn(name);
            doReturn(tabList).when(player).getTabList();
            player.server = Server.byName(server);
            return player;
        }

        @NotNull
        @Override
        public String getFeatureName() {
            return "Test";
        }

        @Override
        public void onJoin(@NotNull ProxyPlayer player) {
            displayed.put(player.getName(), player.getServer().getName());
        }

        @Override
        public void onServerSwitch(@NotNull ProxyPlayer player) {
            displayed.put(player.getName(), player.getServer().getName());
        }

        @Override
        public void onQuit(@NotNull ProxyPlayer player) {
            displayed.remove(player.getName());
        }
    }

    static UUID id(String name) {
        return UUID.nameUUIDFromBytes(name.getBytes());
    }

    private class FakeProxySupport extends ProxySupport {

        private final FakeProxy owner;

        FakeProxySupport(FakeProxy owner) {
            super("test");
            this.owner = owner;
        }

        @Override
        public void sendMessage(@NotNull String message) {
            if (message.length() > MAX_MESSAGE_SIZE) return; // Same as the real messenger
            String action = readAction(message);
            sent.add(action);
            if (lost.test(action)) return;
            for (FakeProxy proxy : proxies) {
                if (!proxy.connected) continue;
                Runnable delivery = () -> {
                    if (proxy.running) proxy.run(() -> proxy.support.processMessage(message));
                };
                if (delayed.test(action)) {
                    delayedDeliveries.add(delivery);
                } else {
                    deliveries.add(delivery);
                }
            }
        }

        private String readAction(String message) {
            try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(message)))) {
                in.readUTF();
                return in.readUTF();
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        }

        @Override
        protected long currentTimeMillis() {
            return time;
        }

        @Override
        public void register() {
        }

        @Override
        public void unregister() {
        }
    }

    private class FakeCpu extends CpuManager {

        private final ThreadExecutor thread;

        FakeCpu(FakeProxy owner) {
            thread = new ThreadExecutor("test") {

                @Override
                public void executeLater(@NotNull TimedCaughtTask task, int delayMillis) {
                    schedule(task, delayMillis, 0);
                }

                @Override
                public void repeatTask(@NotNull TimedCaughtTask task, int intervalMilliseconds) {
                    schedule(task, intervalMilliseconds, intervalMilliseconds);
                }

                private void schedule(TimedCaughtTask runnable, int delay, int interval) {
                    Task task = new Task();
                    task.proxy = owner;
                    task.task = runnable;
                    task.time = time + delay;
                    task.interval = interval;
                    tasks.add(task);
                }
            };
        }

        @Override
        public ThreadExecutor getProcessingThread() {
            return thread;
        }

        @Override
        public void runMeasuredTask(@NotNull String feature, @NotNull String type, @NotNull Runnable task) {
            new TimedCaughtTask(this, task, feature, type).run();
        }
    }
}
