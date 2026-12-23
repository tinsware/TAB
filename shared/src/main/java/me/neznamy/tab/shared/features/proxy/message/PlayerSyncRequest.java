package me.neznamy.tab.shared.features.proxy.message;

import com.google.common.io.ByteArrayDataInput;
import com.google.common.io.ByteArrayDataOutput;
import lombok.AllArgsConstructor;
import lombok.ToString;
import me.neznamy.tab.shared.features.proxy.ProxySupport;
import org.jetbrains.annotations.NotNull;

/**
 * Message requesting one specific proxy to send all of its players again.
 */
@AllArgsConstructor
@ToString
public class PlayerSyncRequest extends ProxyMessage {

    /** ID of the proxy which should respond */
    @NotNull private final String target;

    /**
     * Creates new instance and reads data from byte input.
     *
     * @param   in
     *          Input stream to read from
     */
    public PlayerSyncRequest(@NotNull ByteArrayDataInput in) {
        target = in.readUTF();
    }

    @Override
    public void write(@NotNull ByteArrayDataOutput out) {
        out.writeUTF(target);
    }

    @Override
    public void process(@NotNull ProxySupport proxySupport) {
        if (!target.equals(proxySupport.getProxy().toString())) return;
        new LoadRequest().process(proxySupport);
    }
}
