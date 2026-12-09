package com.app.aisheildme.namtran.tier1_ui.navigation

import androidx.annotation.Keep
import kotlinx.serialization.Serializable

sealed interface Destination

@Serializable
data object SplashRoute : Destination

@Serializable
data object OnboardingRoute : Destination

@Serializable
data object LoginRoute : Destination

@Serializable
data object SignupRoute : Destination

@Serializable
data class BasicInfoRoute(
    val firstName: String,
    val lastName: String,
    val email: String,
    val password: String,
    val confirmPassword: String,
) : Destination

@Keep
enum class VerifyFlow { Signup, Reset }

@Serializable
data class VerifyEmailRoute(
    val email: String,
    val flow: VerifyFlow,
) : Destination

@Serializable
data object SetupProfileRoute : Destination

@Serializable
data object CreateVaultPinRoute : Destination

@Serializable
data class ResetPasswordRoute(val token: String? = null) : Destination {
    val isChangeMode: Boolean get() = token == null
}

@Serializable
data object DashboardRoute : Destination

@Serializable
data class FoldersRoute(val openCreate: Boolean = false) : Destination

@Serializable
data class DocumentsRoute(
    val folderName: String,
    val categoryId: Int = -1,
) : Destination

@Serializable
data class ShareRoute(
    val documentId: Int,
    val title: String = "",
) : Destination

@Serializable
data object NotificationRoute : Destination

@Serializable
data object HealthcareRoute : Destination

@Serializable
data object AppointmentDetailRoute : Destination

@Serializable
data object RetailRoute : Destination

@Serializable
data object RetailDetailRoute : Destination

@Serializable
data object BankingRoute : Destination

/** Banking → one vault account's transactions. [title] is e.g. "Checking ****6789". */
@Serializable
data class BankAccountRoute(val accountId: Long, val title: String) : Destination

/** Banking → money out grouped by payee, to mark personal, business or not spending before asking. */
@Serializable
data object BankPayeeReviewRoute : Destination

/** Banking → payments to credit cards, matched with each card's side and statements. */
@Serializable
data object CardPaymentsRoute : Destination

/** Banking → the credit scores the user typed in. */
@Serializable
data object CreditScoresRoute : Destination

/** Banking → credit report files imported into the vault. */
@Serializable
data object CreditReportsRoute : Destination

@Serializable
data object InsuranceRoute : Destination

@Serializable
data object AddInsurancePolicyRoute : Destination

@Serializable
data class InsurancePolicyDetailRoute(val policyId: Long) : Destination

@Serializable
data object CheckInHistoryRoute : Destination

@Serializable
data object AddInvoiceRoute : Destination

@Serializable
data object EditProfileRoute : Destination

@Serializable
data object ResetPinRoute : Destination

@Serializable
data object AvailabilityRoute : Destination

@Serializable
data class StaticPageRoute(val slug: String = "privacy-policy") : Destination

@Serializable
data object CheckInFormRoute : Destination

@Serializable
data object CheckInPreviewRoute : Destination

@Serializable
data object CheckInReportRoute : Destination

/** Banking → Import bank file (OFX, QFX or QBO). Opened only after the vault is unlocked. */
@Serializable
data object BankImportRoute : Destination

/** Healthcare → Import health records (FHIR file). Opened only after the vault is unlocked. */
@Serializable
data object HealthImportRoute : Destination

/** The agent chat (Ask AI-ShieldMe). Opened only after the vault is unlocked. */
@Serializable
data object AgentChatRoute : Destination

/** Debug builds only: the Tier 3 test bench. */
@Serializable
data object AgentLabRoute : Destination
