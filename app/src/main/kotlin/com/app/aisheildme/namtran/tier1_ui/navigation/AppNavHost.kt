package com.app.aisheildme.namtran.tier1_ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.app.aisheildme.namtran.BuildConfig
import com.app.aisheildme.namtran.tier1_ui.feature.agentlab.AgentLabScreen
import com.app.aisheildme.namtran.tier1_ui.feature.agent.AgentChatScreen
import com.app.aisheildme.namtran.tier1_ui.feature.healthimport.HealthImportScreen
import com.app.aisheildme.namtran.tier1_ui.feature.bankimport.BankImportScreen
import com.app.aisheildme.namtran.tier1_ui.feature.auth.basicinfo.BasicInfoScreen
import com.app.aisheildme.namtran.tier1_ui.feature.auth.login.LoginScreen
import com.app.aisheildme.namtran.tier1_ui.feature.auth.onboarding.OnboardingScreen
import com.app.aisheildme.namtran.tier1_ui.feature.auth.resetpassword.ResetPasswordScreen
import com.app.aisheildme.namtran.tier1_ui.feature.auth.setupprofile.SetupProfileScreen
import com.app.aisheildme.namtran.tier1_ui.feature.auth.signup.SignupScreen
import com.app.aisheildme.namtran.tier1_ui.feature.auth.splash.SplashScreen
import com.app.aisheildme.namtran.tier1_ui.feature.auth.vaultpin.CreateVaultPinScreen
import com.app.aisheildme.namtran.tier1_ui.feature.auth.verifyemail.VerifyEmailScreen
import com.app.aisheildme.namtran.core.common.DetailHandoff
import com.app.aisheildme.namtran.tier1_ui.feature.banking.BankAccountScreen
import com.app.aisheildme.namtran.tier1_ui.feature.banking.BankPayeeReviewScreen
import com.app.aisheildme.namtran.tier1_ui.feature.banking.CreditReportsScreen
import com.app.aisheildme.namtran.tier1_ui.feature.banking.CardPaymentsScreen
import com.app.aisheildme.namtran.tier1_ui.feature.banking.CreditScoresScreen
import com.app.aisheildme.namtran.tier1_ui.feature.banking.BankingScreen
import com.app.aisheildme.namtran.tier1_ui.feature.bookkeeper.AddInvoiceScreen
import com.app.aisheildme.namtran.tier1_ui.feature.checkin.CheckInFormScreen
import com.app.aisheildme.namtran.tier1_ui.feature.checkin.CheckInPreviewScreen
import com.app.aisheildme.namtran.tier1_ui.feature.checkin.CheckInReportScreen
import com.app.aisheildme.namtran.tier1_ui.feature.checkinhistory.CheckInHistoryScreen
import com.app.aisheildme.namtran.tier1_ui.feature.dashboard.DashboardScreen
import com.app.aisheildme.namtran.tier1_ui.feature.documents.DocumentsScreen
import com.app.aisheildme.namtran.tier1_ui.feature.folders.FoldersScreen
import com.app.aisheildme.namtran.tier1_ui.feature.healthcare.AppointmentDetailScreen
import com.app.aisheildme.namtran.tier1_ui.feature.healthcare.HealthcareScreen
import com.app.aisheildme.namtran.tier1_ui.feature.home.Industry
import com.app.aisheildme.namtran.tier1_ui.feature.insurance.AddInsurancePolicyScreen
import com.app.aisheildme.namtran.tier1_ui.feature.insurance.InsurancePolicyDetailScreen
import com.app.aisheildme.namtran.tier1_ui.feature.insurance.InsuranceScreen
import com.app.aisheildme.namtran.tier1_ui.feature.notification.NotificationScreen
import com.app.aisheildme.namtran.tier1_ui.feature.profile.AvailabilityScreen
import com.app.aisheildme.namtran.tier1_ui.feature.profile.EditProfileScreen
import com.app.aisheildme.namtran.tier1_ui.feature.profile.ResetPinScreen
import com.app.aisheildme.namtran.tier1_ui.feature.profile.StaticPageScreen
import com.app.aisheildme.namtran.tier1_ui.feature.retail.RetailDetailScreen
import com.app.aisheildme.namtran.tier1_ui.feature.retail.RetailScreen
import com.app.aisheildme.namtran.tier1_ui.feature.share.ShareScreen
import com.app.aisheildme.namtran.tier1_ui.feature.vault.VaultGateDialog
import com.app.aisheildme.namtran.tier1_ui.feature.vault.VaultGateViewModel

@Composable
fun AppNavHost(
    handoff: DetailHandoff,
    navController: NavHostController = rememberNavController(),
    appViewModel: AppViewModel = hiltViewModel(),
) {
    LaunchedEffect(Unit) {
        appViewModel.sessionEnded.collect {
            navController.navigateAndClear(LoginRoute)
        }
    }

    NavHost(navController = navController, startDestination = SplashRoute) {

        if (BuildConfig.DEBUG) {
            composable<AgentLabRoute> {
                AgentLabScreen(onBack = navController::popBackStack)
            }
        }

        composable<AgentChatRoute> {
            AgentChatScreen(onBack = navController::popBackStack)
        }

        composable<SplashRoute> {
            SplashScreen(
                onOnboarding = { navController.navigateReplacing(OnboardingRoute) },
                onLogin = { navController.navigateReplacing(LoginRoute) },
                onCreateVaultPin = { navController.navigateAndClear(CreateVaultPinRoute) },
                onDashboard = { navController.navigateAndClear(DashboardRoute) },
            )
        }

        composable<OnboardingRoute> {
            OnboardingScreen(
                onFinished = { navController.navigateReplacing(LoginRoute) },
            )
        }

        composable<LoginRoute> {
            LoginScreen(
                onAuthenticated = { user, email ->
                    AuthFlow.routeAfterAuth(navController, user, email)
                },
                onVerifyOtp = { email, flow ->
                    navController.navigate(VerifyEmailRoute(email, flow))
                },
                onSignup = { navController.navigateReplacing(SignupRoute) },
            )
        } 

        composable<SignupRoute> {
            SignupScreen(
                onContinue = { account ->
                    navController.navigate(
                        BasicInfoRoute(
                            firstName = account.firstName,
                            lastName = account.lastName,
                            email = account.email,
                            password = account.password,
                            confirmPassword = account.confirmPassword,
                        ),
                    )
                },
                onLogin = { navController.navigateReplacing(LoginRoute) },
            )
        }

        composable<BasicInfoRoute> {
            BasicInfoScreen(
                // The account is created and signed in on the device; no email code step.
                onRegistered = { navController.navigateAndClear(SetupProfileRoute) },
            )
        }

        composable<VerifyEmailRoute> {
            VerifyEmailScreen(
                onResetToken = { token ->
                    navController.navigateReplacing(ResetPasswordRoute(token))
                },
            )
        }

        composable<SetupProfileRoute> {
            SetupProfileScreen(
                onDashboard = { navController.navigateAndClear(DashboardRoute) },
                onCreateVaultPin = { navController.navigateReplacing(CreateVaultPinRoute) },
            )
        }

        composable<CreateVaultPinRoute> {
            CreateVaultPinScreen(
                onPinSet = { navController.navigateAndClear(DashboardRoute) },
            )
        }

        composable<ResetPasswordRoute> {
            ResetPasswordScreen(
                onDone = { navController.navigateAndClear(LoginRoute) },
                onBack = { navController.popBackStack() },
            )
        }

        composable<DashboardRoute> {
            val vaultViewModel: VaultGateViewModel = hiltViewModel()
            val vaultState by vaultViewModel.state.collectAsStateWithLifecycle()

            DashboardScreen(
                onOpenFolder = { category ->
                    vaultViewModel.requestUnlock {
                        navController.navigate(
                            DocumentsRoute(
                                folderName = category.name,
                                categoryId = category.id,
                            ),
                        )
                    }
                },
                onSeeAllFolders = { navController.navigate(FoldersRoute()) },
                onNotifications = { navController.navigate(NotificationRoute) },
                onIndustry = { industry ->
                    when (industry) {
                        Industry.Retail -> navController.navigate(RetailRoute)
                        // Banking lists the vault's accounts, so it opens after the vault PIN or biometrics.
                        Industry.Banking -> vaultViewModel.requestUnlock { navController.navigate(BankingRoute) }
                        Industry.Healthcare -> navController.navigate(HealthcareRoute)
                        Industry.Insurance -> navController.navigate(InsuranceRoute)
                    }
                },
                onAddFolder = { navController.navigate(FoldersRoute(openCreate = true)) },
                onEditProfile = { navController.navigate(EditProfileRoute) },
                onPrivacyPolicy = { navController.navigate(StaticPageRoute()) },
                onChangePassword = {
                    navController.navigate(ResetPasswordRoute(token = null))
                },
                onResetPin = { navController.navigate(ResetPinRoute) },
                onAvailability = { navController.navigate(AvailabilityRoute) },
                onCheckInHistory = { navController.navigate(CheckInHistoryRoute) },
                onLoggedOut = { navController.navigateAndClear(LoginRoute) },
                // Answers contain health data, so the chat opens only after the vault PIN or biometrics.
                onAskAgent = { vaultViewModel.requestUnlock { navController.navigate(AgentChatRoute) } },
                onAgentLab = if (BuildConfig.DEBUG) {
                    { navController.navigate(AgentLabRoute) }
                } else {
                    null
                },
            )

            VaultGateDialog(
                state = vaultState,
                onPinChange = vaultViewModel::onPinChange,
                onPinSubmit = vaultViewModel::onPinSubmit,
                onBiometricSuccess = vaultViewModel::onBiometricSuccess,
                onBiometricPrompted = vaultViewModel::onBiometricPrompted,
                onDismiss = vaultViewModel::onDismiss,
            )
        }

        composable<FoldersRoute> {
            val vaultViewModel: VaultGateViewModel = hiltViewModel()
            val vaultState by vaultViewModel.state.collectAsStateWithLifecycle()

            FoldersScreen(
                onBack = navController::popBackStack,
                onOpenFolder = { category ->
                    vaultViewModel.requestUnlock {
                        navController.navigate(
                            DocumentsRoute(
                                folderName = category.name,
                                categoryId = category.id,
                            ),
                        )
                    }
                },
            )

            VaultGateDialog(
                state = vaultState,
                onPinChange = vaultViewModel::onPinChange,
                onPinSubmit = vaultViewModel::onPinSubmit,
                onBiometricSuccess = vaultViewModel::onBiometricSuccess,
                onBiometricPrompted = vaultViewModel::onBiometricPrompted,
                onDismiss = vaultViewModel::onDismiss,
            )
        }

        composable<DocumentsRoute> {
            DocumentsScreen(
                onBack = navController::popBackStack,
                onShare = { document ->
                    navController.navigate(
                        ShareRoute(documentId = document.id, title = document.title),
                    )
                },
            )
        }

        composable<ShareRoute> {
            ShareScreen(
                onBack = navController::popBackStack,
                onShared = { navController.popBackStack() },
            )
        }

        composable<NotificationRoute> {
            NotificationScreen(onBack = navController::popBackStack)
        }

        composable<HealthcareRoute> {
            val vaultViewModel: VaultGateViewModel = hiltViewModel()
            val vaultState by vaultViewModel.state.collectAsStateWithLifecycle()
            HealthcareScreen(
                onBack = navController::popBackStack,
                onOpenAppointment = { appointment ->
                    handoff.put(DetailHandoff.APPOINTMENT, appointment)
                    navController.navigate(AppointmentDetailRoute)
                },
                onCheckIn = { navController.navigate(CheckInFormRoute) },
                onCheckInHistory = { navController.navigate(CheckInHistoryRoute) },
                // Importing writes health records into the vault, so it opens after the vault PIN or biometrics.
                onImportRecords = { vaultViewModel.requestUnlock { navController.navigate(HealthImportRoute) } },
            )
            VaultGateDialog(
                state = vaultState,
                onPinChange = vaultViewModel::onPinChange,
                onPinSubmit = vaultViewModel::onPinSubmit,
                onBiometricSuccess = vaultViewModel::onBiometricSuccess,
                onBiometricPrompted = vaultViewModel::onBiometricPrompted,
                onDismiss = vaultViewModel::onDismiss,
            )
        }

        composable<HealthImportRoute> {
            HealthImportScreen(
                onBack = navController::popBackStack,
                onAskAgent = { navController.navigate(AgentChatRoute) },
            )
        }

        composable<AppointmentDetailRoute> {
            AppointmentDetailScreen(
                appointment = handoff.get(DetailHandoff.APPOINTMENT),
                onBack = navController::popBackStack,
            )
        }

        composable<RetailRoute> {
            RetailScreen(
                onBack = navController::popBackStack,
                onOpenOrder = { order ->
                    handoff.put(DetailHandoff.RETAIL_ORDER, order)
                    navController.navigate(RetailDetailRoute)
                },
            )
        }

        composable<RetailDetailRoute> {
            RetailDetailScreen(
                order = handoff.get(DetailHandoff.RETAIL_ORDER),
                onBack = navController::popBackStack,
            )
        }

        // Opened from the dashboard after the vault PIN or biometrics; the gate here covers an unlock
        // that expired while the screen was open.
        composable<BankingRoute> {
            val vaultViewModel: VaultGateViewModel = hiltViewModel()
            val vaultState by vaultViewModel.state.collectAsStateWithLifecycle()
            BankingScreen(
                onBack = navController::popBackStack,
                onOpenAccount = { account ->
                    vaultViewModel.requestUnlock {
                        navController.navigate(
                            BankAccountRoute(account.bank_account_id, account.account_name ?: "Account"),
                        )
                    }
                },
                onImportFile = { vaultViewModel.requestUnlock { navController.navigate(BankImportRoute) } },
                onReviewPayees = { vaultViewModel.requestUnlock { navController.navigate(BankPayeeReviewRoute) } },
                onCardPayments = { vaultViewModel.requestUnlock { navController.navigate(CardPaymentsRoute) } },
                onCreditScores = { vaultViewModel.requestUnlock { navController.navigate(CreditScoresRoute) } },
                onCreditReports = { vaultViewModel.requestUnlock { navController.navigate(CreditReportsRoute) } },
            )
            VaultGateDialog(
                state = vaultState,
                onPinChange = vaultViewModel::onPinChange,
                onPinSubmit = vaultViewModel::onPinSubmit,
                onBiometricSuccess = vaultViewModel::onBiometricSuccess,
                onBiometricPrompted = vaultViewModel::onBiometricPrompted,
                onDismiss = vaultViewModel::onDismiss,
            )
        }

        composable<BankImportRoute> {
            BankImportScreen(
                onBack = navController::popBackStack,
                onAskAgent = { navController.navigate(AgentChatRoute) },
            )
        }

        composable<BankAccountRoute> {
            BankAccountScreen(onBack = navController::popBackStack)
        }

        composable<BankPayeeReviewRoute> {
            BankPayeeReviewScreen(onBack = navController::popBackStack)
        }

        composable<CardPaymentsRoute> {
            CardPaymentsScreen(onBack = navController::popBackStack)
        }

        composable<CreditScoresRoute> {
            CreditScoresScreen(onBack = navController::popBackStack)
        }

        composable<CreditReportsRoute> {
            CreditReportsScreen(onBack = navController::popBackStack)
        }

        composable<InsuranceRoute> {
            InsuranceScreen(
                onBack = navController::popBackStack,
                onAddPolicy = { navController.navigate(AddInsurancePolicyRoute) },
                onOpenPolicy = { id -> navController.navigate(InsurancePolicyDetailRoute(id)) },
            )
        }

        composable<AddInsurancePolicyRoute> {
            AddInsurancePolicyScreen(
                onBack = navController::popBackStack,
                onSaved = { id ->
                    navController.popBackStack()
                    navController.navigate(InsurancePolicyDetailRoute(id))
                },
            )
        }

        composable<InsurancePolicyDetailRoute> {
            InsurancePolicyDetailScreen(
                onBack = navController::popBackStack,
                onDeleted = { navController.popBackStack() },
            )
        }

        composable<CheckInHistoryRoute> {
            CheckInHistoryScreen(onBack = navController::popBackStack)
        }

        composable<AddInvoiceRoute> {
            AddInvoiceScreen(onBack = navController::popBackStack)
        }

        composable<EditProfileRoute> {
            EditProfileScreen(onBack = navController::popBackStack)
        }

        composable<ResetPinRoute> {
            ResetPinScreen(onBack = navController::popBackStack)
        }

        composable<AvailabilityRoute> {
            AvailabilityScreen(onBack = navController::popBackStack)
        }

        composable<StaticPageRoute> {
            StaticPageScreen(onBack = navController::popBackStack)
        }

        composable<CheckInFormRoute> {
            CheckInFormScreen(
                onBack = navController::popBackStack,
                onPreview = { navController.navigate(CheckInPreviewRoute) },
            )
        }

        composable<CheckInPreviewRoute> {
            CheckInPreviewScreen(
                onBack = navController::popBackStack,
                onReport = { navController.navigate(CheckInReportRoute) },
            )
        }

        composable<CheckInReportRoute> {
            CheckInReportScreen(
                onDone = {
                    navController.popBackStack(HealthcareRoute, inclusive = false)
                },
            )
        }
    }
}
