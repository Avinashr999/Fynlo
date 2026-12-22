@file:Suppress(
    "ASSIGNED_BUT_NEVER_ACCESSED_VARIABLE",
    "UNUSED_VARIABLE",
    "LocalVariableName",
    "NAME_SHADOWING"
)
package app.fynlo.ui

import app.fynlo.ui.screens.settings.CorrectionDialog
import androidx.compose.animation.*
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.WorkOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.filled.Business
import androidx.compose.material.icons.automirrored.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import app.fynlo.ui.screens.FundingDialog
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import app.fynlo.data.AuthManager
import app.fynlo.data.remote.CloudProgress
import androidx.navigation.NavController
import androidx.navigation.NavType
import androidx.navigation.navArgument
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import app.fynlo.AppLockState
import app.fynlo.FinanceViewModel
import app.fynlo.data.UserPreferences
import app.fynlo.ui.screens.*
import app.fynlo.ui.components.*
import app.fynlo.data.SyncStatus
import app.fynlo.data.PinManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import app.fynlo.ui.theme.*

sealed class Screen(val route: String, val label: String, val icon: ImageVector) {
    object Home : Screen("home", "Home", Icons.Default.Home)
    object History : Screen("history", "History", Icons.AutoMirrored.Filled.ReceiptLong)
    object Lending : Screen("lending", "Lending", Icons.Default.Group)
    object Debts : Screen("debts", "Debts", Icons.Default.CreditCard)
    object Loans : Screen("loans_hub", "Loans", Icons.Default.Handshake)
    object Invest : Screen("invest", "Invest", Icons.Outlined.WorkOutline)
    object Spend : Screen("spend", "Expenses", Icons.Outlined.AccountBalanceWallet)
    object Settings : Screen("settings", "Settings", Icons.Default.Settings)
    object BookCheck : Screen("book_check", "Book check", Icons.Default.Verified)
    object About : Screen("about", "About", Icons.Default.Info)
    object People : Screen("people", "Contact Book", Icons.Default.Group)
    object Budgets : Screen("budgets", "Budgeting", Icons.Default.AccountBalanceWallet)
    object Goals : Screen("goals", "Savings Goals", Icons.Default.Star)
    object Profile  : Screen("profile",  "Profile",  Icons.Default.Person)
    object FlowWizard : Screen("flow_wizard", "Flow Wizard", Icons.Default.AutoAwesome)
    object Projects  : Screen("projects",       "Projects",         Icons.Default.Business)
    object Recurring  : Screen("recurring",      "Recurring",        Icons.Default.Repeat)
    object Monthly    : Screen("monthly",        "Monthly Summary",  Icons.Default.DateRange)
    object ProfitLoss : Screen("profit_loss",    "Profit & Loss",    Icons.AutoMirrored.Filled.List)
    object DebtPayoff : Screen("debt_payoff",    "Debt Payoff",      Icons.Default.Schedule)
    object NetWorthH  : Screen("net_worth_hist", "Net Worth History",Icons.AutoMirrored.Filled.TrendingUp)
    object MoneyFlow  : Screen("money_flow",     "Money Flow",       Icons.Default.SwapHoriz)
    object LoanCalc   : Screen("loan_calc",      "EMI Calculator",   Icons.Default.Calculate)
    object Reports     : Screen("reports_hub",   "Reports",          Icons.Outlined.Description)
    object GlobalSearch: Screen("global_search",  "Search",           Icons.Default.Search)
    object Calendar    : Screen("collection_calendar", "Collection Calendar", Icons.Default.CalendarMonth)
    object InterestIncome : Screen("interest_income", "Interest Income", Icons.AutoMirrored.Filled.TrendingUp)
}

val bottomNavItems = listOf(
    Screen.Home,
    Screen.Loans,
    Screen.Invest,
    Screen.Reports,
    Screen.Spend
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainNavigation(viewModel: FinanceViewModel) {
    val navController = rememberNavController()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState()
    
    var showSheet by remember { mutableStateOf(false) }
    @Suppress("ASSIGNED_BUT_NEVER_ACCESSED_VARIABLE")     var showExpenseDialog by remember { mutableStateOf(false) }
    var addTxnIsIncome by remember { mutableStateOf(false) }
    var showLendingDialog by remember { mutableStateOf(false) }
    var showDebtDialog by remember { mutableStateOf(false) }
    var showInvestmentDialog by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val snackbarHostState = remember { SnackbarHostState() }
    val privacy = viewModel.isPrivacyMode.collectAsState()
    LaunchedEffect(privacy.value) {
        if (privacy.value) snackbarHostState.currentSnackbarData?.dismiss()
    }
    val app = context.applicationContext as app.fynlo.FynloApplication
    // A remembered local choice never authorizes sync or bypasses the PIN.
    var isLoggedIn by remember {
        mutableStateOf(app.authManager.isSignedInWithGoogle || UserPreferences.getLocalGuestSync(app))
    }
    val authUser by app.authManager.user.collectAsState()
    val hasCloudAccount = authUser?.providerData
        ?.any { it.providerId == com.google.firebase.auth.GoogleAuthProvider.PROVIDER_ID } == true
    val pinManager = remember { PinManager(context) }

    LaunchedEffect(Unit) {
        viewModel.feedbackEvents.collect { message ->
            snackbarHostState.showSnackbar(
                message = if (privacy.value) "Balances hidden" else message,
                withDismissAction = false,
                duration = SnackbarDuration.Short,
            )
        }
    }

    // Start locked if PIN is set
    var isPinUnlocked by remember { mutableStateOf(!pinManager.isPinSet) }

    fun leaveLedger() {
        isLoggedIn = false
        isPinUnlocked = !pinManager.isPinSet
        scope.launch { UserPreferences.setLocalGuest(app, false) }
    }

    LaunchedEffect(hasCloudAccount) {
        if (hasCloudAccount) UserPreferences.setLocalGuest(app, false)
    }

    // Re-lock when app comes back from background (AppLockState set by MainActivity.onStop)
    if (AppLockState.isLocked && pinManager.isPinSet) {
        isPinUnlocked = false
        AppLockState.unlock()
    }

    // Onboarding + Setup — show only on first launch (DataStore-backed)
    var showOnboarding by remember { mutableStateOf(!UserPreferences.getOnboardingDoneSync(context)) }
    var showSetup by remember { mutableStateOf(!UserPreferences.getSetupDoneSync(context)) }

    if (showOnboarding) {
        OnboardingScreen(onComplete = {
            kotlinx.coroutines.MainScope().launch {
                UserPreferences.setOnboardingDone(context, true)
            }
            showOnboarding = false
        })
        return
    }

    if (showSetup) {
        FirstLaunchSetupScreen(onComplete = {
            kotlinx.coroutines.MainScope().launch {
                UserPreferences.setSetupDone(context, true)
            }
            showSetup = false
        })
        return
    }

    // Offline banner — use real network state, not Firestore status
    val isOffline = remember {
        val cm = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val network = cm.activeNetwork
        val caps = cm.getNetworkCapabilities(network)
        caps == null || !caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.let { initial ->
        var offline by remember { mutableStateOf(initial) }
        DisposableEffect(Unit) {
            val cm = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            val callback = object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) { offline = false }
                override fun onLost(network: android.net.Network) { offline = true }
            }
            cm.registerDefaultNetworkCallback(callback)
            onDispose { cm.unregisterNetworkCallback(callback) }
        }
        offline
    }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route
    // Strip any query args (e.g. "loans_hub?tab=1") so route comparisons still match.
    val baseRoute = currentRoute?.substringBefore("?")
    val topBarState = rememberTopAppBarState()
    val topBarBehavior = TopAppBarDefaults.enterAlwaysScrollBehavior(topBarState)
    LaunchedEffect(baseRoute) { topBarState.heightOffset = 0f; topBarState.contentOffset = 0f }

    // C07 fix (UX_AUDIT §C07): the Scaffold FAB opens the QuickActionMenu
    // (all transaction types). Hide it on screens that have their own
    // contextual add-affordance — otherwise the user sees two FABs (or a
    // FAB + an `+` icon in the header) competing for the same intent.
    // Added in 3.2.12: Budgets, Goals, Recurring — each owns its own
    // "Add Budget" / "Add Goal" / "Add Recurring" entry point.
    val showFab = false

    // Routes that provide their own full-screen chrome (own top bar) — the outer
    // app bar/bottom bar must hide to avoid duplicate back arrows.
    val isFullScreenRoute = currentRoute == Screen.GlobalSearch.route ||
        currentRoute?.startsWith("customer/") == true ||
        currentRoute?.startsWith("debt/") == true ||
        currentRoute?.startsWith("statement/") == true

    val syncStatus by viewModel.syncStatus.collectAsState()
    val cloud by viewModel.cloudProgress.collectAsState(initial = CloudProgress())
    val confirmed = cloud.takeIf { hasCloudAccount && it.uid == authUser?.uid }
    val delayed = confirmed?.delayed == true
    LaunchedEffect(delayed, isPinUnlocked) {
        if (delayed && isPinUnlocked) viewModel.showFeedback(cloudStatusPresentation(syncStatus, true, true).message)
    }
    var startupSyncStartedFeedbackShown by remember { mutableStateOf(false) }
    var startupSyncFinishedFeedbackShown by remember { mutableStateOf(false) }

    LaunchedEffect(syncStatus, isLoggedIn, isPinUnlocked, hasCloudAccount) {
        if (!hasCloudAccount) {
            startupSyncStartedFeedbackShown = false
            startupSyncFinishedFeedbackShown = false
            return@LaunchedEffect
        }
        if (!isLoggedIn || !isPinUnlocked) return@LaunchedEffect
        when (syncStatus) {
            SyncStatus.Initialising,
            SyncStatus.Syncing -> {
                if (!startupSyncStartedFeedbackShown) {
                    startupSyncStartedFeedbackShown = true
                    viewModel.showFeedback("Checking cloud backup...")
                }
            }
            SyncStatus.Synced -> {
                if (startupSyncStartedFeedbackShown && !startupSyncFinishedFeedbackShown) {
                    startupSyncFinishedFeedbackShown = true
                    viewModel.showFeedback("Cloud backup synced")
                }
            }
            SyncStatus.Offline -> {
                if (startupSyncStartedFeedbackShown && !startupSyncFinishedFeedbackShown) {
                    startupSyncFinishedFeedbackShown = true
                    viewModel.showFeedback("Offline - changes sync when reconnected")
                }
            }
            is SyncStatus.Error -> {
                if (startupSyncStartedFeedbackShown && !startupSyncFinishedFeedbackShown) {
                    startupSyncFinishedFeedbackShown = true
                    viewModel.showFeedback("Cloud backup needs attention")
                }
            }
        }
    }

    if (!isLoggedIn) {
        LoginScreen(onSignedIn = {
            scope.launch {
                UserPreferences.setLocalGuest(app, !app.authManager.isSignedInWithGoogle)
                isLoggedIn = true
            }
        })
        return
    }

    if (!isPinUnlocked) {
        PinScreen(
            mode      = PinMode.ENTER,
            onSuccess = { isPinUnlocked = true },
            onSkip    = null
        )
        return
    }

    val navProject  by viewModel.currentProject.collectAsState()
    val navCurrencyCode = navProject?.currency ?: "INR"

    // Dialog Triggering
    if (showExpenseDialog && !privacy.value) {
        val navAccounts by viewModel.accounts.collectAsState()
        val navDebts by viewModel.debts.collectAsState()
        val existingTransactionsForDialog by viewModel.transactions.collectAsState()
        // 3.2.59 — wire real account / investment / debt names so the
        // source picker is a dropdown of existing entities (orphan fix).
        val allInvestments by viewModel.investments.collectAsState()
        AddTransactionDialog(
            onDismiss = { showExpenseDialog = false },
            projectId = viewModel.currentProjectId.collectAsState().value.ifBlank { "personal" },
            accountIds = navAccounts.groupBy { it.name }.mapValues { it.value.singleOrNull()?.id.orEmpty() },
            onConfirm = { txn, approved, repeatMonthly ->
                viewModel.addReviewedTransaction(txn, approved, repeatMonthly)
                showExpenseDialog = false
            },
            initialIsIncome = addTxnIsIncome,
            rememberLastCategory = { isIncome -> viewModel.rememberLastTransactionCategory(isIncome) },
            onRecordCategory = { isIncome, cat -> viewModel.recordTransactionCategory(isIncome, cat) },
            currencyCode    = navCurrencyCode,
            cashAccounts    = navAccounts.filter { it.type.equals("Cash", ignoreCase = true) }.map { it.name },
            bankAccounts    = navAccounts.map { it.name },
            investmentNames = allInvestments.map { it.name },
            debtNames       = navDebts.map { it.name },
            existingTransactions = existingTransactionsForDialog,
        )
    }
    
    if (showLendingDialog && !privacy.value) {
        AddLendingDialog(
            viewModel = viewModel,
            onDismiss = { showLendingDialog = false },
            onConfirm = { borrower, source ->
                viewModel.addBorrowerWithSource(borrower, source)
                viewModel.showFeedback("Loan added")
                showLendingDialog = false
            }
        )
    }
    
    if (showDebtDialog && !privacy.value) {
        AddDebtDialog(
            viewModel = viewModel,
            onDismiss = { showDebtDialog = false },
            onConfirm = { debt, destination ->
                viewModel.addDebtWithDestination(debt, destination)
                viewModel.showFeedback("Debt added")
                showDebtDialog = false
            }
        )
    }

    // Auto-log recurring transactions once on each app session start
    androidx.compose.runtime.LaunchedEffect(Unit) {
        viewModel.triggerDueRecurring(automatic = true)
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, viewModel) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                viewModel.financialAnalyticsDelegate.refreshDay()
                kotlinx.coroutines.delay(60_000)
            }
        }
    }

    val ledgerDay by viewModel.financialAnalyticsDelegate.ledgerDay.collectAsState()
    LaunchedEffect(navProject?.id, ledgerDay) {
        if (navProject == null) return@LaunchedEffect
        // Use UI totals only as a change signal. The saved amounts come from one Room read.
        viewModel.financialSummary.map {
            Triple(it.totalAssets, it.totalDebtPrincipal, it.totalDebtInterest)
        }.distinctUntilChanged().collect { viewModel.saveSnapshotNow() }
    }

    var splitFunding by remember { mutableStateOf(false) }
    if (splitFunding && !privacy.value) {
        FundingDialog(viewModel,
            viewModel.currentProjectId.collectAsState().value.ifBlank { "personal" },
            viewModel.accounts.collectAsState().value, viewModel.debts.collectAsState().value,
            viewModel.investments.collectAsState().value, viewModel.transactions.collectAsState().value,
            navCurrencyCode) { splitFunding = false }
    }
    if (showInvestmentDialog && !privacy.value) {
        val navAccounts by viewModel.accounts.collectAsState()
        val navDebts by viewModel.debts.collectAsState()
        AddInvestmentDialog(
            onSplit = { showInvestmentDialog = false; splitFunding = true },
            accounts  = navAccounts,
            debts     = navDebts,
            currencyCode = navCurrencyCode,
            onDismiss = { showInvestmentDialog = false },
            onConfirm = { req: InvestmentSaveRequest ->
                when (req.sourceType) {
                    "account"       -> viewModel.addInvestmentFundedByAccount(req.investment, req.sourceAccountName, req.sourceAccountId)
                    "existing_debt" -> req.sourceDebt?.let { viewModel.addInvestmentFundedByExistingDebt(req.investment, it) }
                    "new_loan"      -> req.newLoan?.let { viewModel.addInvestmentFundedByNewLoan(req.investment, it) }
                    else            -> viewModel.addInvestmentWithSource(req.investment, req.sourceAccountName)
                }
                viewModel.showFeedback("Investment added")
                showInvestmentDialog = false
            }
        )
    }

    val canNavigateBack = baseRoute != Screen.Home.route &&
        !bottomNavItems.any { it.route == baseRoute }

    ModalNavigationDrawer(
        drawerState     = drawerState,
        gesturesEnabled = !canNavigateBack,
        drawerContent   = {
            ModalDrawerSheet(
                drawerContainerColor = MaterialTheme.colorScheme.background,
                modifier = Modifier.width(288.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxHeight().verticalScroll(rememberScrollState())
                ) {

                    // ── C20 (3.2.44) — Compact header per audit §C20 ──────────────
                    // Pre-C20 the header was 52dp icon + "Fynlo Ledger" headline + a
                    // "Personal Finance Manager" tagline = ~120dp tall (~25%
                    // of drawer vertical). Now it's a single row: 40dp avatar
                    // + user name + email. Drops the tagline (it's still on
                    // the About screen) and surfaces the signed-in identity
                    // (audit: "Avinash's name/email exists per Profile but
                    // isn't surfaced here").
                    val authForDrawer = remember { AuthManager() }
                    val hasSignedInProfile = authForDrawer.userName.isNotBlank() || authForDrawer.userEmail.isNotBlank()
                    val drawerUserName = authForDrawer.userName.ifBlank {
                        if (hasSignedInProfile) "Signed in" else "Local mode"
                    }
                    val drawerUserEmail = authForDrawer.userEmail.ifBlank {
                        if (hasSignedInProfile) "Google sync available" else "Sign in from Profile to sync"
                    }

                    Surface(
                        modifier = Modifier.fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 10.dp),
                        shape = RoundedCornerShape(0.dp),
                        color = Color.Transparent,
                        tonalElevation = 0.dp,
                        border = null,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            FynloBrandMark(size = 36.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    drawerUserName,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                                Text(
                                    drawerUserEmail,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                                )
                                Spacer(Modifier.height(6.dp))
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                ) {
                                    Text(
                                        if (hasSignedInProfile) "Google account" else "Local ledger",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.12f)
                    )

                    Spacer(Modifier.height(6.dp))

                    // ── C20 (3.2.44) — Items ordered by usage frequency per audit
                    // §C20 fix #3 ("Order items by usage frequency, not semantic
                    // group. Top 3-5: most-tapped destinations"). The top group
                    // gets primary tint via accent=true; secondary items below
                    // stay grey. Bottom-nav destinations (Home/Loans/Invest/
                    // Reports/Expenses) are NOT in the drawer — they have
                    // primary entry points already; the drawer is the
                    // *secondary* navigation surface.
                    //
                    // Removed "Investments" drawer entry — it was a duplicate
                    // of the bottom-nav "Invest" tab; reduces noise + matches
                    // the audit's icon-consistency point (drawer ShowChart vs
                    // bottom-nav TrendingUp).
                    DrawerItem(Icons.Default.Settings, "Settings",
                        currentRoute == Screen.Settings.route,
                        accent = false) {
                        navController.navigate(Screen.Settings.route)
                        scope.launch { drawerState.close() }
                    }
                    DrawerItem(Icons.Default.Person, "Profile & Security",
                        currentRoute == Screen.Profile.route,
                        accent = false) {
                        navController.navigate(Screen.Profile.route)
                        scope.launch { drawerState.close() }
                    }
                    DrawerItem(Icons.Default.AccountBalanceWallet, "Budgeting",
                        currentRoute == Screen.Budgets.route,
                        accent = false) {
                        navController.navigate(Screen.Budgets.route)
                        scope.launch { drawerState.close() }
                    }
                    DrawerItem(Icons.Default.Star, "Savings Goals",
                        currentRoute == Screen.Goals.route,
                        accent = false) {
                        navController.navigate(Screen.Goals.route)
                        scope.launch { drawerState.close() }
                    }
                    DrawerItem(Icons.Default.Group, "Contact Book",
                        currentRoute == Screen.People.route,
                        accent = false) {
                        navController.navigate(Screen.People.route)
                        scope.launch { drawerState.close() }
                    }

                    DrawerDivider()

                    // Secondary destinations (grey tint).
                    DrawerItem(Icons.Default.History, "Transaction history",
                        baseRoute == Screen.History.route) {
                        navController.navigate(Screen.History.route)
                        scope.launch { drawerState.close() }
                    }
                    DrawerItem(Icons.Default.Repeat, "Recurring Transactions",
                        currentRoute == Screen.Recurring.route) {
                        navController.navigate(Screen.Recurring.route)
                        scope.launch { drawerState.close() }
                    }
                    DrawerItem(Icons.Default.Business, "Manage Projects",
                        currentRoute == Screen.Projects.route) {
                        navController.navigate(Screen.Projects.route)
                        scope.launch { drawerState.close() }
                    }
                    // 3.2.17 — EMI Calculator was registered as a route since 3.0
                    // but had ZERO entry points in the UI. Adding here keeps it
                    // discoverable; also exposed as a tile on the Reports hub.
                    DrawerItem(Icons.Default.Calculate, "EMI Calculator",
                        currentRoute == Screen.LoanCalc.route) {
                        navController.navigate(Screen.LoanCalc.route)
                        scope.launch { drawerState.close() }
                    }
                    DrawerItem(Icons.Default.Info, "About & Disclaimer",
                        currentRoute == Screen.About.route) {
                        navController.navigate(Screen.About.route)
                        scope.launch { drawerState.close() }
                    }

                    DrawerDivider()

                    // ── Logout ────────────────────────────────────────────────
                    NavigationDrawerItem(
                        icon     = { Icon(Icons.AutoMirrored.Filled.Logout, null,
                            tint = SemanticRed) },
                        label    = { Text("Logout & Lock",
                            color = SemanticRed,
                            fontWeight = FontWeight.SemiBold) },
                        selected = false,
                        onClick  = { leaveLedger(); scope.launch { drawerState.close() } },
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )

                    Spacer(Modifier.height(24.dp))
                } // close Column
            } // close ModalDrawerSheet
        }  // close drawerContent
    ) {
        Scaffold(
            modifier = if (isFullScreenRoute) Modifier else Modifier.nestedScroll(topBarBehavior.nestedScrollConnection),
            contentWindowInsets = WindowInsets(0.dp),
            topBar = {
                if (!isFullScreenRoute) {
                    LedgerAppTopBar(
                        title = ledgerNavigationTitle(baseRoute),
                        showBrand = baseRoute == Screen.Home.route,
                        scrollBehavior = topBarBehavior,
                        canNavigateBack = canNavigateBack,
                        isPrivacy = privacy.value,
                        syncStatus = syncStatus,
                        delayed = delayed,
                        hasCloudAccount = hasCloudAccount,
                        onBack = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            navController.navigateUp()
                        },
                        onMenu = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            scope.launch { drawerState.open() }
                        },
                        onHome = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            navController.navigate(Screen.Home.route) {
                                popUpTo(Screen.Home.route) { saveState = true; inclusive = false }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        onTogglePrivacy = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.togglePrivacyMode()
                        },
                        onSearch = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            navController.navigate(Screen.GlobalSearch.route)
                        },
                        onSyncClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val msg = cloudStatusPresentation(syncStatus, hasCloudAccount, delayed).message
                            val last = if (hasCloudAccount) "\n" + lastSyncLabel(confirmed?.lastSuccess ?: 0L) else ""
                            viewModel.showFeedback(msg + last)
                        },
                    )
                }
            },
            snackbarHost = {
                SnackbarHost(hostState = snackbarHostState) { data ->
                    Snackbar(
                        snackbarData = data,
                        shape = RoundedCornerShape(16.dp),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    )
                }
            },
            bottomBar = {
                if (!isFullScreenRoute)
                LedgerBottomNav(
                    items = bottomNavItems,
                    selectedRoute = baseRoute,
                    onSelect = { screen ->
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                if (baseRoute != screen.route) {
                                    navController.navigate(screen.route) {
                                        // A primary tab always opens its root, never a drawer/detail
                                        // route previously saved beneath that tab.
                                        popUpTo(Screen.Home.route) {
                                            inclusive = false
                                            saveState = false
                                        }
                                        launchSingleTop = true
                                        restoreState = false
                                    }
                                }
                    }
                )
            },
            floatingActionButton = {
                if (showFab && !privacy.value) {
                    FloatingActionButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            showSheet = true
                        },
                        modifier = Modifier.size(58.dp),
                        shape = RoundedCornerShape(16.dp),
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "Quick Add", modifier = Modifier.size(30.dp))
                    }
                }
            },
            floatingActionButtonPosition = FabPosition.Center
        ) { innerPadding ->
            Column(modifier = Modifier.padding(innerPadding)) {
                // Offline banner
                AnimatedVisibility(
                    visible = isOffline,
                    enter   = expandVertically(),
                    exit    = shrinkVertically()
                ) {
                    Surface(color = MaterialTheme.colorScheme.errorContainer) {
                        Row(
                            modifier              = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment     = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(Icons.Default.CloudOff, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onErrorContainer)
                            Text("No internet \u2014 changes will sync when reconnected",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer)
                        }
                    }
                }
                CorrectionDialog(viewModel)
                NavHost(
                navController = navController,
                startDestination = Screen.Home.route,
                modifier = Modifier.weight(1f),
                enterTransition = {
                    val isBottomNav = bottomNavItems.any {
                        initialState.destination.route == it.route ||
                        targetState.destination.route == it.route
                    }
                    if (isBottomNav)
                        fadeIn(animationSpec = androidx.compose.animation.core.tween(TemplateMotionDurationMs, easing = androidx.compose.animation.core.FastOutSlowInEasing))
                    else
                        slideInHorizontally(
                            animationSpec = androidx.compose.animation.core.tween(
                                TemplateMotionDurationMs,
                                easing = androidx.compose.animation.core.FastOutSlowInEasing,
                            )
                        ) { (it * 0.25f).toInt() } + fadeIn(androidx.compose.animation.core.tween(TemplateMotionDurationMs))
                },
                exitTransition = {
                    val isBottomNav = bottomNavItems.any {
                        initialState.destination.route == it.route ||
                        targetState.destination.route == it.route
                    }
                    if (isBottomNav)
                        fadeOut(animationSpec = androidx.compose.animation.core.tween(160))
                    else
                        slideOutHorizontally(
                            animationSpec = androidx.compose.animation.core.tween(220, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                        ) { -(it * 0.25f).toInt() } + fadeOut(androidx.compose.animation.core.tween(180))
                },
                popEnterTransition = {
                    slideInHorizontally(
                        animationSpec = androidx.compose.animation.core.tween(220, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                    ) { -(it * 0.25f).toInt() } + fadeIn(androidx.compose.animation.core.tween(220))
                },
                popExitTransition = {
                    slideOutHorizontally(
                        animationSpec = androidx.compose.animation.core.tween(
                            200,
                            easing = androidx.compose.animation.core.FastOutSlowInEasing,
                        )
                    ) { (it * 0.25f).toInt() } + fadeOut(androidx.compose.animation.core.tween(180))
                }
            ) {
                // Default new destinations to private, including deep links and outgoing transitions.
                fun androidx.navigation.NavGraphBuilder.ledgerPage(
                    route: String,
                    arguments: List<androidx.navigation.NamedNavArgument> = emptyList(),
                    content: @Composable (androidx.navigation.NavBackStackEntry) -> Unit,
                ) {
                    composable(route, arguments) { entry ->
                        if (privacy.value && route != Screen.Home.route && route != Screen.About.route) {
                            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center) {
                                Icon(Icons.Default.VisibilityOff, null)
                                Text("Balances hidden", style = MaterialTheme.typography.titleMedium)
                                Button(onClick = { viewModel.togglePrivacyMode() }) { Text("Show balances") }
                                TextButton(onClick = { navController.navigateUp() }) { Text("Back") }
                            }
                        } else content(entry)
                    }
                }
                ledgerPage(Screen.Home.route) {
                    HomeScreenModern(
                        viewModel = viewModel,
                        onNavigateToScreen = { route -> navController.navigate(route) }
                    )
                }
                ledgerPage(Screen.History.route) { TransactionHistoryScreen(viewModel) }
                ledgerPage(
                    route = "loans_hub?tab={tab}",
                    arguments = listOf(navArgument("tab") { type = NavType.IntType; defaultValue = 0 })
                ) { backStackEntry ->
                    LoansHubScreen(
                        viewModel = viewModel,
                        onNavigateToDetail     = { id -> navController.navigate("customer/$id") },
                        onNavigateToDebtDetail = { id -> navController.navigate("debt/$id") },
                        onNavigateToCalendar   = { navController.navigate(Screen.Calendar.route) },
                        // 3.2.63 — plumbed through so the Payoff plan tile inside
                        // the Owed-tab DebtScreen actually navigates instead of
                        // hitting the default no-op lambda.
                        onNavigateToPayoffPlan = { navController.navigate(Screen.DebtPayoff.route) },
                        initialTab = backStackEntry.arguments?.getInt("tab") ?: 0,
                    )
                }
                ledgerPage(Screen.Lending.route) {
                    LendingScreen(
                        viewModel = viewModel,
                        onNavigateToDetail = { id -> navController.navigate("customer/$id") },
                        onNavigateToCalendar = { navController.navigate(Screen.Calendar.route) }
                    )
                }
                ledgerPage(Screen.Debts.route) {
                    DebtScreen(
                        viewModel = viewModel,
                        onNavigateToDetail     = { id -> navController.navigate("debt/$id") },
                        // Payoff Planner is pure math on existing data, so keep it
                        // directly reachable in the private-use app.
                        onNavigateToPayoffPlan = { navController.navigate(Screen.DebtPayoff.route) },
                    )
                }
                ledgerPage(Screen.Invest.route) { InvestmentScreen(viewModel, onOpenDebt = { id -> navController.navigate("debt/$id") }) }
                ledgerPage(Screen.Spend.route) { SpendScreen(viewModel) }
                ledgerPage(Screen.Settings.route) {
                    SettingsScreen(
                        viewModel = viewModel,
                        onNavigateToAbout = { navController.navigate(Screen.About.route) },
                        onNavigateToLedgerIssue = { issue ->
                            when (issue.recordType) {
                                "loan" -> navController.navigate("customer/${issue.recordId}")
                                "debt" -> navController.navigate("debt/${issue.recordId}")
                                "transaction", "payment", "debt_payment" -> navController.navigate(Screen.History.route)
                                "investment" -> navController.navigate(Screen.Invest.route)
                                "account" -> navController.navigate(Screen.Home.route)
                                else -> navController.navigate(Screen.History.route)
                            }
                        },
                        openBookCheck = false,
                    )
                }
                ledgerPage(
                    route = "settings-bookCheck={bookCheck}",
                    arguments = listOf(navArgument("bookCheck") { type = NavType.BoolType; defaultValue = false })
                ) { backStackEntry ->
                    SettingsScreen(
                        viewModel = viewModel,
                        onNavigateToAbout = { navController.navigate(Screen.About.route) },
                        onNavigateToLedgerIssue = { issue ->
                            when (issue.recordType) {
                                "loan" -> navController.navigate("customer/${issue.recordId}")
                                "debt" -> navController.navigate("debt/${issue.recordId}")
                                "transaction", "payment", "debt_payment" -> navController.navigate(Screen.History.route)
                                "investment" -> navController.navigate(Screen.Invest.route)
                                "account" -> navController.navigate(Screen.Home.route)
                                else -> navController.navigate(Screen.History.route)
                            }
                        },
                        openBookCheck = backStackEntry.arguments?.getBoolean("bookCheck") ?: false,
                    )
                }
                ledgerPage(Screen.BookCheck.route) {
                    SettingsScreen(
                        viewModel = viewModel,
                        onNavigateToAbout = { navController.navigate(Screen.About.route) },
                        onNavigateToLedgerIssue = { issue ->
                            when (issue.recordType) {
                                "loan" -> navController.navigate("customer/${issue.recordId}")
                                "debt" -> navController.navigate("debt/${issue.recordId}")
                                "transaction", "payment", "debt_payment" -> navController.navigate(Screen.History.route)
                                "investment" -> navController.navigate(Screen.Invest.route)
                                "account" -> navController.navigate(Screen.Home.route)
                                else -> navController.navigate(Screen.History.route)
                            }
                        },
                        openBookCheck = true,
                    )
                }
                ledgerPage(Screen.About.route) { AboutScreen() }
                ledgerPage(Screen.People.route) { PeopleScreen(viewModel) }
                ledgerPage(Screen.Budgets.route) { BudgetScreen(viewModel) }
                ledgerPage(Screen.Goals.route) { GoalScreen(viewModel) }
                ledgerPage(Screen.Profile.route) { ProfileScreen(onLogout = { leaveLedger() }, viewModel = viewModel) }
                ledgerPage(Screen.Projects.route) { ProjectsScreen(viewModel) }
                ledgerPage(Screen.Recurring.route)  { RecurringScreen(viewModel) }
                ledgerPage(Screen.Monthly.route)    { MonthlySummaryScreen(viewModel) }
                ledgerPage(Screen.ProfitLoss.route) { ProfitLossScreen(viewModel) }
                ledgerPage(Screen.DebtPayoff.route) { DebtPayoffScreen(viewModel) }
                ledgerPage(Screen.NetWorthH.route)  { NetWorthHistoryScreen(viewModel) }
                ledgerPage(Screen.MoneyFlow.route)   { MoneyFlowScreen(viewModel) }
                ledgerPage(Screen.LoanCalc.route)    { LoanCalculatorScreen() }
                ledgerPage(Screen.Calendar.route) {
                    CollectionCalendarScreen(
                        viewModel = viewModel,
                        onNavigateBack = { navController.navigateUp() },
                        onNavigateToBorrower = { id -> navController.navigate("customer/$id") },
                        onNavigateToDebt = { id -> navController.navigate("debt/$id") },
                    )
                }
                ledgerPage(Screen.GlobalSearch.route) {
                    GlobalSearchScreen(
                        viewModel                = viewModel,
                        onNavigateBack           = { navController.popBackStack() },
                        onNavigateToCustomerDetail = { id -> navController.navigate("customer/$id") }
                    )
                }
                ledgerPage(Screen.Reports.route) {
                    ReportsHubScreen(
                        viewModel             = viewModel,
                        onNavigateToPL        = { navController.navigate(Screen.ProfitLoss.route) },
                        onNavigateToNetWorth  = { navController.navigate(Screen.NetWorthH.route) },
                        onNavigateToMoneyFlow = { navController.navigate(Screen.MoneyFlow.route) },
                        onNavigateToInterest  = { navController.navigate(Screen.InterestIncome.route) },
                        onNavigateToMonthly   = { navController.navigate(Screen.Monthly.route) },
                        onNavigateToDebtPayoff = { navController.navigate(Screen.DebtPayoff.route) },
                        onNavigateToLoanCalc  = { navController.navigate(Screen.LoanCalc.route) },
                    )
                }
                ledgerPage(Screen.InterestIncome.route) {
                    InterestIncomeScreen(
                        viewModel      = viewModel,
                        onNavigateBack = { navController.navigateUp() }
                    )
                }
                ledgerPage(Screen.FlowWizard.route) {
                    SmartFlowWizardScreen(
                        viewModel = viewModel,
                        onNavigateBack = { navController.navigateUp() }
                    )
                }
                
                ledgerPage("customer/{borrowerId}") { backStackEntry ->
                    val borrowerId = backStackEntry.arguments?.getString("borrowerId") ?: ""
                    CustomerDetailScreen(
                        borrowerId = borrowerId,
                        viewModel = viewModel,
                        onNavigateBack = { navController.navigateUp() }
                    )
                }

                // C12 Stage 3 (3.2.28) — Owed-side detail screen (audit §C12 #5–#7).
                // Mirrors customer/{borrowerId}: tap a row in DebtScreen / Loans Hub
                // (Owed tab) → DebtDetailScreen hosts Pay / Edit / Delete + payment
                // history. The row itself is now action-free per audit #6.
                ledgerPage("debt/{debtId}") { backStackEntry ->
                    val debtId = backStackEntry.arguments?.getString("debtId") ?: ""
                    DebtDetailScreen(
                        debtId = debtId,
                        viewModel = viewModel,
                        onNavigateBack = { navController.navigateUp() }
                    )
                }

                ledgerPage("statement/{accountName}") { backStackEntry ->
                    val accountName = backStackEntry.arguments?.getString("accountName") ?: ""
                    AccountStatementScreen(
                        accountName = accountName,
                        viewModel = viewModel,
                        onNavigateBack = { navController.navigateUp() }
                    )
                }
            }

            if (showSheet && !privacy.value) {
                ModalBottomSheet(
                    onDismissRequest = { showSheet = false },
                    sheetState = sheetState
                ) {
                    QuickActionMenu(
                        navController = navController,
                        onActionClick = { actionType ->
                            showSheet = false
                            when (actionType) {
                                "expense" -> { addTxnIsIncome = false; showExpenseDialog = true }
                                "income"  -> { addTxnIsIncome = true; showExpenseDialog = true }
                                "lending" -> showLendingDialog = true
                                "debt" -> showDebtDialog = true
                                "invest" -> showInvestmentDialog = true
                            }
                        }
                    )
                }
            }
            } // close Column
        }
    }
}

@Composable
fun QuickActionMenu(navController: NavController, onActionClick: (String) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "Quick Log",
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            modifier = Modifier.padding(top = 4.dp, bottom = 20.dp)
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            ActionItem(Icons.Default.Remove, "Expense", SemanticRed) { onActionClick("expense") }
            ActionItem(Icons.Default.Add, "Income", Emerald500) { onActionClick("income") }
            ActionItem(Icons.Default.Handshake, "Lend", SemanticBlue) { onActionClick("lending") }
            ActionItem(Icons.Default.CreditCard, "Debt", SemanticAmber) { onActionClick("debt") }
            ActionItem(Icons.AutoMirrored.Filled.ShowChart, "Invest", Carbon500) { onActionClick("invest") }
        }

        Spacer(Modifier.height(20.dp))
        TextButton(onClick = { navController.navigate(Screen.FlowWizard.route) }) {
            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp), tint = Emerald500)
            Spacer(Modifier.width(6.dp))
            Text("Use Smart Flow Wizard", color = Emerald500, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
fun ActionItem(icon: ImageVector, label: String, color: Color, onClick: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FilledIconButton(
            onClick = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onClick()
            },
            modifier = Modifier.size(54.dp),
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = color.copy(alpha = 0.12f),
                contentColor = color
            )
        ) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(26.dp))
        }
        Spacer(Modifier.height(8.dp))
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

// ── Drawer helper composables ────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LedgerAppTopBar(
    title: String,
    showBrand: Boolean,
    scrollBehavior: TopAppBarScrollBehavior,
    canNavigateBack: Boolean,
    isPrivacy: Boolean,
    syncStatus: SyncStatus,
    delayed: Boolean,
    hasCloudAccount: Boolean,
    onBack: () -> Unit,
    onMenu: () -> Unit,
    onHome: () -> Unit,
    onTogglePrivacy: () -> Unit,
    onSearch: () -> Unit,
    onSyncClick: () -> Unit,
) {
    var showTools by remember { mutableStateOf(false) }
    TopAppBar(
        title = {
            Row(
                if (showBrand) Modifier.clickable(onClick = onHome) else Modifier,
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (showBrand) FynloBrandMark(size = 28.dp)
                Text(title, style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        },
        navigationIcon = {
            IconButton(onClick = if (canNavigateBack) onBack else onMenu) {
                Icon(if (canNavigateBack) Icons.AutoMirrored.Filled.ArrowBack else Icons.Default.Menu,
                    if (canNavigateBack) "Back" else "Menu")
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.background,
            scrolledContainerColor = MaterialTheme.colorScheme.background,
        ),
        scrollBehavior = scrollBehavior,
        actions = {
            IconButton(onClick = onSyncClick) {
                SyncStatusBadge(status = syncStatus, hasCloudAccount = hasCloudAccount, delayed = delayed)
            }
            Box {
                IconButton(onClick = { showTools = true }) {
                    Icon(Icons.Default.MoreVert, "Search and privacy")
                }
                DropdownMenu(expanded = showTools, onDismissRequest = { showTools = false }) {
                    DropdownMenuItem(
                        text = { Text("Search") },
                        leadingIcon = { Icon(Icons.Default.Search, null) },
                        onClick = { showTools = false; onSearch() },
                    )
                    DropdownMenuItem(
                        text = { Text(if (isPrivacy) "Show balances" else "Hide balances") },
                        leadingIcon = { Icon(if (isPrivacy) Icons.Default.Visibility else Icons.Default.VisibilityOff, null) },
                        onClick = { showTools = false; onTogglePrivacy() },
                    )
                }
            }
        },
    )
}

@Composable
private fun LedgerBottomNav(
    items: List<Screen>,
    selectedRoute: String?,
    onSelect: (Screen) -> Unit,
) {
    Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 10.dp, vertical = 4.dp)) {
        Surface(
            modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            shadowElevation = 2.dp,
        ) {
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).selectableGroup()) {
                items.forEach { screen ->
                    val selected = selectedRoute == screen.route
                    val tint by animateColorAsState(
                        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        animationSpec = tween(TemplateMotionDurationMs),
                        label = "navigation-color",
                    )
                    val indicator by animateColorAsState(
                        if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                        animationSpec = tween(TemplateMotionDurationMs), label = "navigation-indicator",
                    )
                    Column(
                        Modifier.weight(1f).heightIn(min = 64.dp)
                            .selectable(selected = selected, role = androidx.compose.ui.semantics.Role.Tab, onClick = { onSelect(screen) })
                            .padding(vertical = 5.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Box(Modifier.size(width = 46.dp, height = 30.dp).background(indicator, CircleShape),
                            contentAlignment = Alignment.Center) {
                            Icon(screen.icon, null, Modifier.size(22.dp), tint = tint)
                        }
                        Text(if (screen == Screen.Spend && androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 360) "Spend" else screen.label,
                            modifier = Modifier.padding(horizontal = 3.dp), style = MaterialTheme.typography.labelMedium, maxLines = 1,
                            autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(9.sp, 12.sp),
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = tint, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
            }
        }
    }
}

@Composable
fun DrawerSectionLabel(title: String) {
    Text(
        text     = title,
        style    = MaterialTheme.typography.labelSmall.copy(
            fontWeight = FontWeight.Medium,
            letterSpacing = androidx.compose.ui.unit.TextUnit(0f,
                androidx.compose.ui.unit.TextUnitType.Sp)
        ),
        color    = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 4.dp)
    )
}

/**
 * C20 (3.2.44) — `accent: Boolean` gives frequently-used items a primary
 * (emerald) tint on the icon even when not selected, per audit §C20 fix #5
 * ("most-used items get fynlo_green_primary tint; rest stay grey"). The
 * selected state still overrides everything with the full emerald treatment
 * + fill background.
 */
@Composable
fun DrawerItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    accent: Boolean = false,
    onClick: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val iconTint = when {
        selected -> MaterialTheme.colorScheme.primary
        accent   -> MaterialTheme.colorScheme.primary
        else     -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val labelColor = when {
        selected -> MaterialTheme.colorScheme.primary
        else     -> MaterialTheme.colorScheme.onSurface
    }
    NavigationDrawerItem(
        icon     = {
            Icon(
                imageVector        = icon,
                contentDescription = null,
                modifier           = Modifier.size(20.dp),
                tint               = iconTint
            )
        },
        label    = {
            Text(
                text       = label,
                style      = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                ),
                color      = labelColor
            )
        },
        selected = selected,
        shape = RoundedCornerShape(8.dp),
        onClick  = {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        },
        colors   = NavigationDrawerItemDefaults.colors(
            selectedContainerColor   = MaterialTheme.colorScheme.primaryContainer,
            unselectedContainerColor = Color.Transparent
        ),
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 1.dp).heightIn(min = 48.dp)
    )
}

@Composable
fun DrawerDivider() {
    HorizontalDivider(
        modifier  = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        thickness = 0.5.dp,
        color     = MaterialTheme.colorScheme.outline.copy(alpha = 0.12f)
    )
}
