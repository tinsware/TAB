package me.neznamy.tab.shared.features.proxy;

import me.neznamy.tab.shared.features.proxy.FakeNetwork.FakeProxy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.TreeSet;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class ProxySupportTest {

    private final FakeNetwork network = new FakeNetwork();

    @AfterEach
    void close() {
        network.close();
    }

    private static Set<String> names(String... names) {
        return new TreeSet<>(Arrays.asList(names));
    }

    @Test
    void shutdownRemovesPlayersImmediately() {
        FakeProxy a = network.start("A1");
        FakeProxy b = network.start("B1", "B2");
        network.seconds(1);
        assertEquals(names("B1", "B2"), a.sees());
        assertEquals(names("A1"), b.sees());

        b.shutdown();
        assertEquals(names(), a.sees());
        network.seconds(60);
        assertEquals(names(), a.sees());
    }

    @Test
    void crashRemovesPlayersAfterTimeout() {
        FakeProxy a = network.start("A1");
        FakeProxy b = network.start("B1");
        FakeProxy c = network.start("C1");
        network.seconds(60);
        assertEquals(names("B1", "C1"), a.sees());

        b.crash();
        network.seconds(15);
        assertEquals(names("B1", "C1"), a.sees());
        network.seconds(17);
        assertEquals(names("C1"), a.sees());
        assertEquals(names("A1"), c.sees());
    }

    @Test
    void crashRightAfterStartIsNoticed() {
        FakeProxy a = network.start("A1");
        network.start("B1").crash();
        network.seconds(32);
        assertEquals(names(), a.sees());
    }

    @Test
    void lateSubscriberGetsAllPlayers() {
        String[] players = IntStream.range(0, 120).mapToObj(i -> "A" + i).toArray(String[]::new);
        network.start(players);
        network.seconds(5);
        FakeProxy b = network.startSubscribingLate("B1");
        network.seconds(1);
        assertEquals(names(), b.sees());
        network.seconds(11);
        assertEquals(names(players), b.sees());
    }

    @Test
    void loadRequestIsAnsweredForManyPlayersWithSkins() {
        String[] players = IntStream.range(0, 120).mapToObj(i -> "A" + i).toArray(String[]::new);
        network.start(players);
        FakeProxy b = network.start();
        network.seconds(1);
        assertEquals(names(players), b.sees());
    }

    @Test
    void restartAfterCrashReplacesOldPlayers() {
        FakeProxy a = network.start();
        network.start("B1", "B2").crash();
        network.seconds(5);
        FakeProxy b = network.start("B1");
        network.seconds(1);
        assertEquals(names("B1", "B2"), a.sees());
        network.seconds(30);
        assertEquals(names("B1"), a.sees());
        assertEquals(b.support.getProxy().toString(), a.support.getProxyPlayers().get(FakeNetwork.id("B1")).getProxy());
    }

    @Test
    void playerMovesWithQuitFirst() {
        FakeProxy a = network.start("P");
        FakeProxy b = network.start();
        FakeProxy c = network.start();
        network.seconds(1);
        a.quit("P");
        b.join("P", "survival");
        network.seconds(1);
        assertEquals("survival", c.displayed.get("P"));
        a.shutdown();
        network.seconds(60);
        assertEquals("survival", c.displayed.get("P"));
    }

    @Test
    void quitFromOldProxyDoesNotRemoveMovedPlayer() {
        FakeProxy a = network.start("P");
        FakeProxy b = network.start();
        FakeProxy c = network.start();
        network.seconds(1);
        b.join("P", "survival");
        a.quit("P");
        network.seconds(1);
        assertEquals("survival", c.displayed.get("P"));
        assertEquals("survival", a.displayed.get("P"));
        a.crash();
        network.seconds(60);
        assertEquals("survival", c.displayed.get("P"));
    }

    @Test
    void outdatedLoadDoesNotMovePlayerBack() {
        FakeProxy a = network.start("P");
        FakeProxy b = network.start();
        FakeProxy c = network.start();
        network.seconds(1);
        network.delayed = "Load"::equals;
        network.start(); // Makes everyone send their players
        network.delayed = action -> false;
        b.join("P", "survival");
        network.releaseDelayed();
        a.quit("P");
        network.seconds(1);
        assertEquals("survival", c.displayed.get("P"));
    }

    @Test
    void lostMessagesAreRecovered() {
        FakeProxy a = network.start("Quits", "Switches");
        FakeProxy b = network.start();
        network.seconds(1);

        network.lost = action -> true;
        a.quit("Quits");
        a.switchServer("Switches", "survival");
        a.join("Joins", "lobby");
        network.seconds(1);
        assertEquals(names("Quits", "Switches"), b.sees());
        assertEquals("lobby", b.displayed.get("Switches"));

        network.lost = action -> false;
        network.seconds(11);
        assertEquals(names("Joins", "Switches"), b.sees());
        assertEquals("survival", b.displayed.get("Switches"));
    }

    @Test
    void lostGoodbyeIsRecovered() {
        FakeProxy a = network.start();
        FakeProxy b = network.start("B1");
        network.seconds(1);
        network.lost = "ProxyQuit"::equals;
        b.shutdown();
        assertEquals(names("B1"), a.sees());
        network.seconds(32);
        assertEquals(names(), a.sees());
    }

    @Test
    void requestsAreLimited() {
        network.start("A1");
        FakeProxy b = network.startSubscribingLate();
        network.lost = "Load"::equals;
        network.seconds(1);
        network.sent.clear();
        b.run(() -> {
            for (int i = 0; i < 10; i++) b.support.requestPlayers("same");
            b.support.requestPlayers("other");
        });
        assertEquals(2, Collections.frequency(network.sent, "PlayerSyncRequest"));
        network.seconds(6);
        b.run(() -> b.support.requestPlayers("same"));
        assertEquals(3, Collections.frequency(network.sent, "PlayerSyncRequest") );
    }

    @Test
    void nothingIsRequestedWhenEverythingIsInSync() {
        network.start("A1");
        network.start("B1");
        network.seconds(120);
        assertFalse(network.sent.contains("PlayerSyncRequest"));
    }

    @Test
    void dataIdsKeepGrowingAfterRestart() {
        FakeProxy a = network.start("A1");
        long old = a.support.getIdCounter().addAndGet(5000);
        a.crash();
        FakeProxy restarted = network.start();
        long before = System.currentTimeMillis();
        while (System.currentTimeMillis() < before + 10) Thread.onSpinWait();
        restarted.join("A1", "lobby");
        assertTrue(restarted.support.getIdCounter().incrementAndGet() > old);
    }
}
