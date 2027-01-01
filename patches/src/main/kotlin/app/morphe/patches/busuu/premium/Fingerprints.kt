package app.morphe.patches.busuu.premium

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.literal

object IsPremiumFingerprint : Fingerprint(
    name = "isPremium",
)

// ApiUser
object ApiUserToStringFingerprint : Fingerprint(
    strings = listOf("ApiUser(legacyUid="),
)

// ApiUserAccess
object ApiUserAccessToStringFingerprint : Fingerprint(
    strings = listOf("ApiUserAccess(tier="),
)

object GetTierFingerprint : Fingerprint(
    name = "getTier",
)

// The signed-in user. The database's user has getHasActiveSubscription too, but not isPremium.
object PremiumUserHasSubscriptionFingerprint : Fingerprint(
    name = "getHasActiveSubscription",
    custom = { _, classDef -> classDef.methods.any { it.name == "isPremium" } },
)

// Reads the local access_data flag that gates locked lessons.
object IsPremiumAccountFingerprint : Fingerprint(
    classFingerprint = Fingerprint(
        strings = listOf("access_data"),
    ),
    name = "isPremiumAccount",
    parameters = listOf(),
    returnType = "Z",
)

// Role ids: 6 = Premium Plus, 7 = Premium Standard.
object SubscriptionStateFingerprint : Fingerprint(
    parameters = listOf("L", "Z", "Z"),
    returnType = "Lcom/busuu/domain/entities/user/SubscriptionStateEnum;",
    filters = listOf(
        literal(6),
        literal(7),
    ),
)

object UserEntityGetAccessTierFingerprint : Fingerprint(
    classFingerprint = Fingerprint(
        strings = listOf("UserEntity(legacyId="),
    ),
    name = "getAccessTier",
    parameters = listOf(),
    returnType = "Ljava/lang/String;",
)
