package me.neznamy.tab.shared.features.proxy.message;

import com.google.common.io.ByteArrayDataInput;
import com.google.common.io.ByteArrayDataOutput;
import lombok.ToString;
import me.neznamy.tab.shared.TAB;
import me.neznamy.tab.shared.data.Server;
import me.neznamy.tab.shared.features.proxy.ProxyPlayer;
import me.neznamy.tab.shared.features.proxy.ProxySupport;
import me.neznamy.tab.shared.platform.TabPlayer;
import org.jetbrains.annotations.NotNull;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Message sent periodically by another proxy with all players connected to it, which
 * allows recovering from any messages that got lost.
 */
@ToString
public class PlayerSync extends ProxyMessage {

    /** Servers of all players connected to the proxy by their UUID */
    @NotNull private final Map<UUID, Server> players = new HashMap<>();

    /**
     * Creates new instance from given players.
     *
     * @param   players
     *          All players connected to this proxy
     */
    public PlayerSync(@NotNull TabPlayer[] players) {
        for (TabPlayer player : players) {
            this.players.put(player.getUniqueId(), player.server);
        }
    }

    /**
     * Creates new instance and reads data from byte input.
     *
     * @param   in
     *          Input stream to read from
     */
    public PlayerSync(@NotNull ByteArrayDataInput in) {
        int count = in.readInt();
        for (int i = 0; i < count; i++) {
            players.put(readUUID(in), Server.byName(in.readUTF()));
        }
    }

    @Override
    public void write(@NotNull ByteArrayDataOutput out) {
        out.writeInt(players.size());
        for (Map.Entry<UUID, Server> entry : players.entrySet()) {
            writeUUID(out, entry.getKey());
            out.writeUTF(entry.getValue().getName());
        }
    }

    @Override
    public void process(@NotNull ProxySupport proxySupport) {
        for (ProxyPlayer player : proxySupport.getProxyPlayers().values()) {
            if (!isFromOwner(player)) continue;
            Server server = players.get(player.getUniqueId());
            if (server == null) {
                proxySupport.removePlayer(player);
            } else if (server != player.getServer()) {
                player.setServer(server);
                TAB.getInstance().getFeatureManager().onServerSwitch(player);
            }
        }
        if (!proxySupport.getProxyPlayers().keySet().containsAll(players.keySet())) {
            proxySupport.requestPlayers(getSender());
        }
    }
}
