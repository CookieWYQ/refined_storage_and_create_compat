package cretae.cookiewyq.rs_create_compat.network;

import cretae.cookiewyq.rs_create_compat.RS_Create_Compat;
import cretae.cookiewyq.rs_create_compat.support.CombustionDisplayEntry;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;

/**
 * S2C：「JEI 展示用的燃烧燃料条目」整表快照 —— 让「燃烧发电」JEI 分类页在<b>专用服务器</b>上也有数据。
 *
 * <p>与 {@link SyncDecompositionDisplayPacket} 同一套形状与上限：载荷里只放<b>注册 id 字符串</b>与数值，
 * 客户端用 {@code BuiltInRegistries} 重新解析；本包属于 {@code network} 包，<b>不得</b>出现任何 JEI 类型。</p>
 */
public record SyncCombustionDisplayPacket(List<CombustionDisplayEntry> entries)
    implements CustomPacketPayload {

    public static final Type<SyncCombustionDisplayPacket> TYPE = new Type<>(
        ResourceLocation.fromNamespaceAndPath(RS_Create_Compat.MODID, "sync_combustion_display"));

    /** 单包最多保留多少条（正常只有十几条；上限只是防御）。 */
    private static final int MAX_ENTRIES = 4096;
    /** 单条最多保留多少个 id（tag 展开后的组可能很大）。 */
    private static final int MAX_IDS = 4096;

    public static final StreamCodec<RegistryFriendlyByteBuf, SyncCombustionDisplayPacket> STREAM_CODEC =
        StreamCodec.of(
            (buf, packet) -> write(buf, packet.entries()),
            buf -> new SyncCombustionDisplayPacket(read(buf))
        );

    public SyncCombustionDisplayPacket {
        entries = entries == null || entries.isEmpty()
            ? List.of()
            : List.copyOf(entries.stream().filter(java.util.Objects::nonNull).toList());
    }

    public static void handle(final SyncCombustionDisplayPacket packet,
                              final net.neoforged.neoforge.network.handling.IPayloadContext ctx) {
        // 只写客户端只读镜像；任何界面动作都在客户端主线程做（与其它 S2C 数据包一致）。
        ctx.enqueueWork(() -> ClientPayloadHooks.get().syncCombustionDisplay(packet));
    }

    private static void write(final RegistryFriendlyByteBuf buf,
                              final List<CombustionDisplayEntry> entries) {
        ByteBufCodecs.VAR_INT.encode(buf, entries.size());
        for (final CombustionDisplayEntry entry : entries) {
            ByteBufCodecs.STRING_UTF8.encode(buf, entry.key());
            ByteBufCodecs.BOOL.encode(buf, entry.fluid());
            ByteBufCodecs.VAR_INT.encode(buf, entry.ids().size());
            for (final String id : entry.ids()) {
                ByteBufCodecs.STRING_UTF8.encode(buf, id);
            }
            ByteBufCodecs.VAR_INT.encode(buf, entry.energy());
            ByteBufCodecs.VAR_INT.encode(buf, entry.amount());
            ByteBufCodecs.VAR_INT.encode(buf, entry.perTick());
        }
    }

    private static List<CombustionDisplayEntry> read(final RegistryFriendlyByteBuf buf) {
        final int entryCount = Math.max(0, ByteBufCodecs.VAR_INT.decode(buf));
        final List<CombustionDisplayEntry> entries = new ArrayList<>(Math.min(entryCount, MAX_ENTRIES));
        for (int i = 0; i < entryCount; i++) {
            final String key = ByteBufCodecs.STRING_UTF8.decode(buf);
            final boolean fluid = ByteBufCodecs.BOOL.decode(buf);
            final int idCount = Math.max(0, ByteBufCodecs.VAR_INT.decode(buf));
            final List<String> ids = new ArrayList<>(Math.min(idCount, MAX_IDS));
            for (int j = 0; j < idCount; j++) {
                final String id = ByteBufCodecs.STRING_UTF8.decode(buf);
                if (j < MAX_IDS) {
                    ids.add(id);
                }
            }
            final int energy = ByteBufCodecs.VAR_INT.decode(buf);
            final int amount = ByteBufCodecs.VAR_INT.decode(buf);
            final int perTick = ByteBufCodecs.VAR_INT.decode(buf);
            if (i < MAX_ENTRIES) {
                entries.add(new CombustionDisplayEntry(key, fluid, ids, energy, amount, perTick));
            }
        }
        return entries;
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
