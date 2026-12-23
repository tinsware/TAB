package me.neznamy.tab.shared.features.proxy.message;

import com.google.common.io.ByteArrayDataOutput;
import lombok.ToString;
import me.neznamy.tab.shared.TAB;
import me.neznamy.tab.shared.features.proxy.ProxySupport;
import me.neznamy.tab.shared.platform.TabPlayer;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;

/**
 * Message sent by another server to request loading of all players connected to this server.
 */
@ToString
public class LoadRequest extends ProxyMessage {

    /** Maximum amount of players sent in a single message */
    private static final int PLAYERS_PER_MESSAGE = 10;

    @Override
    public void write(@NotNull ByteArrayDataOutput out) {
        // Nothing to write anymore
    }

    @Override
    public void process(@NotNull ProxySupport proxySupport) {
        // Split into parts, because messengers silently drop messages over 64KB and skins are large
        TabPlayer[] players = TAB.getInstance().getOnlinePlayers();
        for (int i = 0; i < players.length; i += PLAYERS_PER_MESSAGE) {
            proxySupport.sendMessage(new Load(Arrays.copyOfRange(players, i, Math.min(i + PLAYERS_PER_MESSAGE, players.length))));
        }
        TAB.getInstance().getFeatureManager().onProxyLoadRequest();
    }
}
