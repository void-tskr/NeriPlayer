# Fixed production receipt trust bootstrap (reflection entry from app-api bridge)
-keep class moe.ouom.neriplayer.receipt.trust.TrustedReceiptRuntimeBootstrap {
    public static *** create(moe.ouom.neriplayer.receipt.HerTicketRedeemPort);
}
-keepclassmembers class moe.ouom.neriplayer.receipt.trust.TrustedReceiptRuntimeBootstrap {
    public static *** create(moe.ouom.neriplayer.receipt.HerTicketRedeemPort);
}
