package me.neznamy.tab.shared.features.globalplayerlist;

import me.neznamy.tab.shared.ProtocolVersion;
import me.neznamy.tab.shared.TAB;
import me.neznamy.tab.shared.TabConstants;
import me.neznamy.tab.shared.config.file.ConfigurationSection;
import me.neznamy.tab.shared.data.DataManager;
import me.neznamy.tab.shared.data.Server;
import me.neznamy.tab.shared.features.proxy.ProxyPlayer;
import me.neznamy.tab.shared.features.proxy.ProxySupport;
import me.neznamy.tab.shared.platform.TabList;
import me.neznamy.tab.shared.platform.TabPlayer;
import me.neznamy.tab.shared.platform.decorators.TrackedTabList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.*;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Tests who gets added into tablist by the plugin. Players the server is expected to add must not be there.
 */
class ServersWithoutPlayerlistTest {

    private final TAB tab = mock(TAB.class, RETURNS_DEEP_STUBS);
    private final MockedStatic<TAB> tabStatic = mockStatic(TAB.class);
    private final Map<UUID, ProxyPlayer> proxyPlayers = new HashMap<>();
    private final Map<TabPlayer, Set<String>> tablists = new HashMap<>();
    private GlobalPlayerList feature;

    @BeforeEach
    void load() {
        tabStatic.when(TAB::getInstance).thenReturn(tab);
        Map<Object, Object> map = new HashMap<>();
        map.put("servers-without-playerlist", Collections.singletonList("afk"));
        GlobalPlayerListConfiguration config = GlobalPlayerListConfiguration.fromSection(
                new ConfigurationSection("config.yml", "global-playerlist", map));
        DataManager data = new DataManager();
        doReturn(data).when(tab).getDataManager();
        data.applyConfiguration(config);
        ProxySupport proxy = mock(ProxySupport.class);
        when(proxy.getProxyPlayers()).thenReturn(proxyPlayers);
        doReturn(null).when(tab.getFeatureManager()).getFeature(any());
        doReturn(proxy).when(tab.getFeatureManager()).getFeature(TabConstants.Feature.PROXY_SUPPORT);
        doReturn(null).when(tab).getPlayer(any(UUID.class));
        when(tab.getOnlinePlayers()).thenReturn(new TabPlayer[0]);
        feature = new GlobalPlayerList(config);
        feature.load();
    }

    @AfterEach
    void close() {
        tabStatic.close();
    }

    private TabPlayer join(String name, String server) {
        TabPlayer player = mock(TabPlayer.class);
        Set<String> tablist = new TreeSet<>();
        tablists.put(player, tablist);
        TrackedTabList<?> tabList = mock(TrackedTabList.class);
        doAnswer(i -> tablist.add(i.<TabList.Entry>getArgument(0).getName())).when(tabList).addEntry(any());
        doAnswer(i -> tablist.removeIf(entry -> id(entry).equals(i.getArgument(0)))).when(tabList).removeEntry(any());
        doReturn(tabList).when(player).getTabList();
        when(player.getUniqueId()).thenReturn(id(name));
        when(player.getTablistId()).thenReturn(id(name));
        when(player.getName()).thenReturn(name);
        when(player.getNickname()).thenReturn(name);
        when(player.getVersion()).thenReturn(ProtocolVersion.V1_21_4);
        when(player.canSee(any())).thenReturn(true);
        when(player.isOnline()).thenReturn(true);
        player.server = Server.byName(server);
        feature.onJoin(player);
        return player;
    }

    private void switchServer(TabPlayer player, String server) {
        Server from = player.server;
        player.server = Server.byName(server);
        feature.onServerChange(player, from, player.server);
        tablists.get(player).clear();
        feature.onTabListClear(player);
        feature.getCustomThread().shutdown(); // Wait for the delayed task
    }

    private ProxyPlayer proxyPlayer(String name, String server) {
        ProxyPlayer player = new ProxyPlayer(id(name), id(name), name, Server.byName(server), false, false, null, "proxy");
        proxyPlayers.put(player.getUniqueId(), player);
        feature.onJoin(player);
        return player;
    }

    private static UUID id(String name) {
        return UUID.nameUUIDFromBytes(name.getBytes());
    }

    private void assertAdded(TabPlayer viewer, String... players) {
        assertEquals(new TreeSet<>(Arrays.asList(players)), tablists.get(viewer));
    }

    @Test
    void playersOnConfiguredServerSeeEachOther() {
        TabPlayer a = join("A", "afk");
        TabPlayer b = join("B", "afk");
        TabPlayer c = join("C", "world");
        TabPlayer d = join("D", "world");
        assertAdded(a, "B", "C", "D"); // Everyone except themselves
        assertAdded(b, "A", "C", "D");
        assertAdded(c, "A", "B"); // D is added by the server
        assertAdded(d, "A", "B");

        feature.onQuit(b);
        assertAdded(a, "C", "D");
        assertAdded(c, "A");
    }

    @Test
    void playerEntersConfiguredServer() {
        TabPlayer a = join("A", "afk");
        TabPlayer b = join("B", "world");
        switchServer(b, "afk");
        assertAdded(a, "B");
        assertAdded(b, "A");
    }

    @Test
    void playersOfOtherProxiesOnConfiguredServer() {
        TabPlayer a = join("A", "afk");
        TabPlayer c = join("C", "world");
        ProxyPlayer p = proxyPlayer("P", "afk");
        ProxyPlayer q = proxyPlayer("Q", "world");
        assertAdded(a, "C", "P", "Q");
        assertAdded(c, "A", "P");
        TabPlayer late = join("L", "afk");
        assertAdded(late, "A", "C", "P", "Q");

        q.setServer(Server.byName("afk"));
        feature.onServerSwitch(q);
        assertAdded(a, "C", "L", "P", "Q");

        proxyPlayers.remove(p.getUniqueId());
        feature.onQuit(p);
        assertAdded(a, "C", "L", "Q");
    }
}
