package me.neznamy.tab.shared.features.proxy.message;

import com.google.common.io.ByteArrayDataOutput;
import lombok.ToString;
import me.neznamy.tab.shared.features.proxy.ProxySupport;
import org.jetbrains.annotations.NotNull;

/**
 * Message sent by another proxy when it is shutting down (or reloading), taking all of its players with it.
 */
@ToString
public class ProxyQuit extends ProxyMessage {

    @Override
    public void write(@NotNull ByteArrayDataOutput out) {
        // Sender is all we need
    }

    @Override
    public void process(@NotNull ProxySupport proxySupport) {
        proxySupport.removeProxy(getSender());
    }
}
