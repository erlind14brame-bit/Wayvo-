package com.example

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.data.ThemePreferences
import com.example.data.WayvoRepository
import com.example.data.attemptAutoSignIn
import com.example.data.configureAppCheck
import com.example.data.signOut
import com.example.ui.components.OpenSharedLinkDialog
import com.example.ui.components.SharePlanDialog
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.CreatePlanFlowScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.PlanDetailScreen
import com.example.ui.theme.ThemeMode
import com.example.ui.theme.WayvoTheme
import com.example.util.DateUtils
import com.example.viewmodel.PlansUiState
import com.example.viewmodel.SharedPlanUiState
import com.example.viewmodel.WayvoScreen
import com.example.viewmodel.WayvoViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private var pendingShareIdState by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure App Check with launch intent before any UI, ViewModels, or Firebase operations.
        configureAppCheck(this, intent)

        pendingShareIdState = extractDeepLinkShareId(intent)

        enableEdgeToEdge()
        setContent {
            WayvoAppRoot(
                pendingShareId = pendingShareIdState,
                onConsumePendingShareId = { pendingShareIdState = null },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractDeepLinkShareId(intent)?.let { shareId ->
            pendingShareIdState = shareId
        }
    }

    private fun extractDeepLinkShareId(intent: Intent?): String? {
        val uri = intent?.data ?: return null
        if (uri.scheme.equals("wayvo", ignoreCase = true) && uri.host.equals("plan", ignoreCase = true)) {
            return uri.pathSegments.firstOrNull()?.takeIf { it.isNotBlank() }
        }
        return null
    }
}

@Composable
private fun WayvoAppRoot(
    pendingShareId: String?,
    onConsumePendingShareId: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val themePrefs = remember(context) { ThemePreferences(context.applicationContext) }
    val themeMode by themePrefs.themeMode.collectAsStateWithLifecycle(initialValue = ThemeMode.SYSTEM)
    val credentialManager = remember(context) { CredentialManager.create(context) }

    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }
    var checkedAutoSignIn by remember { mutableStateOf(Firebase.auth.currentUser != null) }

    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    LaunchedEffect(Unit) {
        if (currentUser == null) {
            attemptAutoSignIn(
                context = context,
                credentialManager = credentialManager,
                onAuthSuccess = {
                    currentUser = Firebase.auth.currentUser
                    checkedAutoSignIn = true
                },
                onUnauthenticated = {
                    checkedAutoSignIn = true
                },
                scope = scope,
            )
        }
    }

    val cycleTheme: () -> Unit = {
        val next = when (themeMode) {
            ThemeMode.SYSTEM -> ThemeMode.LIGHT
            ThemeMode.LIGHT -> ThemeMode.DARK
            ThemeMode.DARK -> ThemeMode.SYSTEM
        }
        scope.launch { themePrefs.setThemeMode(next) }
    }

    WayvoTheme(themeMode = themeMode) {
        val user = currentUser
        if (user == null) {
            if (!checkedAutoSignIn) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                }
            } else {
                AuthScreen(
                    themeMode = themeMode,
                    onCycleTheme = cycleTheme,
                    onAuthSuccess = { currentUser = Firebase.auth.currentUser },
                )
            }
        } else {
            val uid = user.uid
            key(uid) {
                AuthenticatedWayvoApp(
                    uid = uid,
                    userName = user.displayName,
                    userEmail = user.email,
                    themeMode = themeMode,
                    pendingShareId = pendingShareId,
                    onConsumePendingShareId = onConsumePendingShareId,
                    onCycleTheme = cycleTheme,
                    onSignOut = {
                        signOut(
                            credentialManager = credentialManager,
                            scope = scope,
                            onSignOutComplete = { currentUser = null },
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun AuthenticatedWayvoApp(
    uid: String,
    userName: String?,
    userEmail: String?,
    themeMode: ThemeMode,
    pendingShareId: String?,
    onConsumePendingShareId: () -> Unit,
    onCycleTheme: () -> Unit,
    onSignOut: () -> Unit,
) {
    val context = LocalContext.current
    val appContext = context.applicationContext

    val vm: WayvoViewModel = viewModel(
        key = uid,
        factory = viewModelFactory {
            initializer {
                WayvoViewModel(repository = WayvoRepository(appContext))
            }
        },
    )

    val screen by vm.screen.collectAsStateWithLifecycle()
    val goalDraft by vm.goalDraft.collectAsStateWithLifecycle()
    val plansState by vm.plansState.collectAsStateWithLifecycle()
    val remainingToday by vm.remainingPlansToday.collectAsStateWithLifecycle()
    val creationState by vm.creationState.collectAsStateWithLifecycle()
    val revisionState by vm.revisionState.collectAsStateWithLifecycle()
    val sharedPlanState by vm.sharedPlanState.collectAsStateWithLifecycle()
    val shareDialog by vm.shareDialog.collectAsStateWithLifecycle()
    val isSharing by vm.isSharing.collectAsStateWithLifecycle()
    val snackbarMessage by vm.snackbar.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    var showOpenSharedDialog by remember { mutableStateOf(false) }

    LaunchedEffect(snackbarMessage) {
        val msg = snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        vm.consumeSnackbar()
    }

    LaunchedEffect(pendingShareId) {
        if (!pendingShareId.isNullOrBlank()) {
            vm.openSharedPlan(pendingShareId)
            onConsumePendingShareId()
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
    ) { innerPadding ->
        when (val current = screen) {
            is WayvoScreen.Home -> {
                HomeScreen(
                    userName = userName,
                    userEmail = userEmail,
                    goalDraft = goalDraft,
                    plansState = plansState,
                    remainingPlansToday = remainingToday,
                    themeMode = themeMode,
                    onGoalDraftChange = vm::updateGoalDraft,
                    onBuildPlan = { vm.startPlanCreation() },
                    onOpenPlan = vm::openPlan,
                    onQuickCompleteDueStep = { planId, stepId ->
                        val plan = (plansState as? PlansUiState.Success)
                            ?.plans?.firstOrNull { it.id == planId }
                        if (plan != null) vm.toggleStepDone(plan, stepId)
                    },
                    onOpenSharedLinkClick = { showOpenSharedDialog = true },
                    onCycleTheme = onCycleTheme,
                    onSignOut = onSignOut,
                    contentPadding = innerPadding,
                )
            }

            is WayvoScreen.CreateFlow -> {
                CreatePlanFlowScreen(
                    state = creationState,
                    onBack = vm::goHome,
                    onUpdateAnswer = vm::updateFollowUpAnswer,
                    onSubmitAnswers = vm::submitFollowUpAnswers,
                    onSkipQuestionsAndBuild = vm::skipFollowUpsAndBuildImmediately,
                    onSetTargetDate = vm::setTargetDate,
                    onBuildPlan = vm::buildPlanNow,
                    onRetry = vm::retryCreation,
                    contentPadding = innerPadding,
                )
            }

            is WayvoScreen.PlanDetail -> {
                val successState = plansState as? PlansUiState.Success
                val plan = successState?.plans?.firstOrNull { it.id == current.planId }
                if (plan == null) {
                    BackHandler(onBack = vm::goHome)
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (plansState is PlansUiState.Loading) {
                            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        } else {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.padding(24.dp),
                            ) {
                                Text(
                                    text = "Plan not found",
                                    style = MaterialTheme.typography.titleLarge,
                                )
                                Button(onClick = vm::goHome) {
                                    Text("Back to home")
                                }
                            }
                        }
                    }
                } else {
                    PlanDetailScreen(
                        plan = plan,
                        readOnly = false,
                        isSharing = isSharing,
                        revisionState = revisionState,
                        onBack = vm::goHome,
                        onCopyPlan = {
                            val text = DateUtils.formatPlanAsPlainText(plan)
                            copyToClipboard(context, plan.title, text)
                            vm.showMessage("Plan copied to clipboard.")
                        },
                        onSharePlan = { vm.sharePlan(plan) },
                        onDeletePlan = { vm.deletePlan(plan) },
                        onToggleStep = { stepId -> vm.toggleStepDone(plan, stepId) },
                        onSnoozeStep = { stepId -> vm.snoozeStepThreeDays(plan, stepId) },
                        onEditStep = { stepId, title, desc, due ->
                            vm.editStep(plan, stepId, title, desc, due)
                        },
                        onAddStep = { title, desc, due, cost ->
                            vm.addCustomStep(plan, title, desc, due, cost)
                        },
                        onDeleteStep = { stepId -> vm.deleteStep(plan, stepId) },
                        onMoveStep = { stepId, dir -> vm.moveStep(plan, stepId, dir) },
                        onRevisePlan = { change -> vm.revisePlan(plan, change) },
                        onDismissRevisionFeedback = vm::dismissRevisionFeedback,
                        contentPadding = innerPadding,
                    )
                }
            }

            is WayvoScreen.SharedPlanView -> {
                BackHandler(onBack = vm::goHome)
                when (val shared = sharedPlanState) {
                    is SharedPlanUiState.Idle,
                    is SharedPlanUiState.Loading -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(innerPadding),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    is SharedPlanUiState.NotFound -> {
                        SharedErrorView(
                            title = "Shared plan not found",
                            message = "This link may have been deleted by its owner or typed incorrectly.",
                            onBack = vm::goHome,
                            modifier = Modifier.padding(innerPadding),
                        )
                    }
                    is SharedPlanUiState.Error -> {
                        SharedErrorView(
                            title = "Couldn't open shared plan",
                            message = shared.message,
                            onBack = vm::goHome,
                            modifier = Modifier.padding(innerPadding),
                        )
                    }
                    is SharedPlanUiState.Success -> {
                        PlanDetailScreen(
                            plan = shared.plan,
                            readOnly = true,
                            onBack = vm::goHome,
                            onCopyPlan = {
                                val text = DateUtils.formatPlanAsPlainText(shared.plan)
                                copyToClipboard(context, shared.plan.title, text)
                                vm.showMessage("Plan copied to clipboard.")
                            },
                            contentPadding = innerPadding,
                        )
                    }
                }
            }
        }
    }

    shareDialog?.let { data ->
        SharePlanDialog(
            data = data,
            onCopyLink = {
                copyToClipboard(context, data.planTitle, data.deepLink)
                vm.showMessage("Share link copied.")
            },
            onSystemShare = {
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, data.planTitle)
                    putExtra(Intent.EXTRA_TEXT, data.plainText)
                }
                context.startActivity(Intent.createChooser(sendIntent, "Share plan"))
            },
            onDismiss = vm::dismissShareDialog,
        )
    }

    if (showOpenSharedDialog) {
        OpenSharedLinkDialog(
            onDismiss = { showOpenSharedDialog = false },
            onOpen = { raw ->
                showOpenSharedDialog = false
                vm.openSharedPlan(raw)
            },
        )
    }
}

@Composable
private fun SharedErrorView(
    title: String,
    message: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(text = title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Button(onClick = onBack) {
                Text("Back to home")
            }
        }
    }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}
