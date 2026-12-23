package me.neznamy.tab.shared.features.proxy;

import com.saicone.delivery4j.Broker;
import com.saicone.delivery4j.MessageChannel;
import me.neznamy.tab.shared.TAB;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class ProxyMessengerSupportTest {

    @Test
    void queuedMessagesAreSentInOrderBeforeClosing() {
        List<String> received = Collections.synchronizedList(new ArrayList<>());
        Broker broker = new Broker() {

            @Override
            protected void onStart() {
                setEnabled(true);
            }

            @Override
            protected void onSend(@NotNull String channel, byte[] data) throws IOException {
                try {
                    Thread.sleep(5);
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
                if (!isEnabled()) throw new IOException("Connection is closed");
                received.add(new MessageChannel(channel).cache(true).decode(data)[0]);
            }
        };
        TAB tab = mock(TAB.class, RETURNS_DEEP_STUBS);
        try (MockedStatic<TAB> tabStatic = mockStatic(TAB.class)) {
            tabStatic.when(TAB::getInstance).thenReturn(tab);
            ProxyMessengerSupport support = new ProxyMessengerSupport("Test", "channel", () -> broker);
            support.register();
            List<String> messages = IntStream.range(0, 50).mapToObj(Integer::toString).collect(Collectors.toList());
            messages.forEach(support::sendMessage);
            support.unregister();
            assertEquals(messages, received);
            verify(tab, never()).getErrorManager();
        }
    }
}
