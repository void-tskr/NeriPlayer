# Fixed production receipt trust bootstrap (reflection entry from app-api bridge)
-keep class moe.ouom.neriplayer.receipt.trust.TrustedReceiptRuntimeBootstrap {
    public static *** create(moe.ouom.neriplayer.receipt.HerTicketRedeemPort);
}
-keepclassmembers class moe.ouom.neriplayer.receipt.trust.TrustedReceiptRuntimeBootstrap {
    public static *** create(moe.ouom.neriplayer.receipt.HerTicketRedeemPort);
}

# Internal unified StateStore bridge (app repository fixed reflection entry)
-keep class moe.ouom.neriplayer.receipt.core.internal.store.HerStateStoreBridge {
    public static *** commitState(java.lang.String, java.lang.String, java.lang.String, long, byte[]);
    public static *** recoverState(java.lang.String, java.lang.String);
}

# Runtime methods called reflectively by app Coordinator (fixed names)
-keepclassmembers class moe.ouom.neriplayer.receipt.trust.TrustedReceiptRuntime {
    public *** verify(...);
    public *** recordEpochFence(...);
    public *** hostRecoveryRequirements(...);
    public *** dispatchQq(...);
    public *** dispatchLocal(...);
}


# Fixed safe runtime bootstrap (app-api reflection entry)
-keep class moe.ouom.neriplayer.receipt.core.TrustedReceiptCoreBootstrap {
    public static *** create(android.content.Context);
}
-keepclassmembers class moe.ouom.neriplayer.receipt.core.TrustedReceiptCoreBootstrap {
    public static *** create(android.content.Context);
}
