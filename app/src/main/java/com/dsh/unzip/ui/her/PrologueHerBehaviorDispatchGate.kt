package com.dsh.unzip.ui.her

internal sealed interface HerBehaviorDispatchGate {
    data object NotManaged : HerBehaviorDispatchGate
    data object Started : HerBehaviorDispatchGate
    data class Deferred(val result: HerStateCommitResult, val nextAt: Long) : HerBehaviorDispatchGate
    data class Denied(val result: HerStateCommitResult, val reason: String) : HerBehaviorDispatchGate
}
