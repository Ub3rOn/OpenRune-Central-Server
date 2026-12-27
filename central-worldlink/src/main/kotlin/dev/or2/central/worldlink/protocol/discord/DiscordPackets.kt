package dev.or2.central.worldlink.protocol.discord

import dev.or2.central.worldlink.protocol.FieldKind
import dev.or2.central.worldlink.protocol.OutboundPacket
import dev.or2.central.worldlink.protocol.WorldOpcodes
import dev.or2.central.worldlink.protocol.WorldPacketOutgoing
import dev.or2.central.worldlink.protocol.outboundFrame

@WorldPacketOutgoing(
    opcode = WorldOpcodes.OP_SERVER_DISCORD_ID_SYNC,
    name = "SERVER_DISCORD_ID_SYNC",
    fields = [FieldKind.LONG, FieldKind.STRING_96],
)
object ServerDiscordIdSyncPacket : OutboundPacket<ServerDiscordIdSyncPacket.Payload> {
    data class Payload(
        val accountId: Long,
        val discordId: String,
    )

    override fun encode(payload: Payload): ByteArray =
        outboundFrame(WorldOpcodes.OP_SERVER_DISCORD_ID_SYNC) {
            writeLong(payload.accountId)
            writeUtf8Truncated(payload.discordId, 96)
        }
}
