package dev.or2.central.admin

sealed interface AdminAction {
    data object ViewAccounts : AdminAction

    data object Punish : AdminAction

    data object ChangeDisplayName : AdminAction

    data object ResetPassword : AdminAction

    data object ViewWorlds : AdminAction

    data object EditWorlds : AdminAction

    data object ViewAudit : AdminAction

    data object ViewWorldKey : AdminAction

    data object EditSave : AdminAction

    data object KickPlayer : AdminAction

    data object ViewContent : AdminAction

    data object EditContent : AdminAction

    data class ChangeRank(val to: AdminRank) : AdminAction
}

sealed interface PolicyResult {
    data object Allowed : PolicyResult

    data class Denied(val status: Int, val message: String) : PolicyResult
}

object AdminPolicy {
    private val NOT_ALLOWED = PolicyResult.Denied(403, "Your rank is not allowed to do that")
    private val TARGET_TOO_HIGH = PolicyResult.Denied(403, "This account has an equal or higher rank than you")
    private val LAST_OWNER = PolicyResult.Denied(409, "At least one owner must remain")

    fun check(actor: AdminRank, action: AdminAction, target: AdminRank? = null, ownerCount: Int = 1): PolicyResult {
        if (!actor.isAtLeast(minimumRank(action))) return NOT_ALLOWED
        if (action is AdminAction.ChangeRank && actor == AdminRank.ADMIN && action.to.isAtLeast(AdminRank.ADMIN)) {
            return NOT_ALLOWED
        }
        if (target != null) {
            if (action == AdminAction.Punish && target == AdminRank.OWNER) return TARGET_TOO_HIGH
            if (actor != AdminRank.OWNER && !actor.isHigherThan(target)) return TARGET_TOO_HIGH
            if (action is AdminAction.ChangeRank &&
                target == AdminRank.OWNER &&
                action.to != AdminRank.OWNER &&
                ownerCount <= 1
            ) {
                return LAST_OWNER
            }
        }
        return PolicyResult.Allowed
    }

    private fun minimumRank(action: AdminAction): AdminRank =
        when (action) {
            AdminAction.ViewAccounts, AdminAction.ViewWorlds, AdminAction.Punish, AdminAction.ViewContent -> AdminRank.MOD
            AdminAction.ChangeDisplayName, AdminAction.ResetPassword, AdminAction.EditWorlds,
            AdminAction.ViewAudit, AdminAction.EditContent, is AdminAction.ChangeRank,
            -> AdminRank.ADMIN
            AdminAction.ViewWorldKey, AdminAction.EditSave, AdminAction.KickPlayer -> AdminRank.OWNER
        }
}
