package com.example.bank

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.bank.ui.theme.BankTheme
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.google.gson.annotations.SerializedName
import com.stripe.android.PaymentConfiguration
import com.stripe.android.paymentsheet.PaymentSheet
import com.stripe.android.paymentsheet.PaymentSheetResult
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.Response
import java.util.concurrent.TimeUnit

// =============================================================================
//  Navigation Routes
// =============================================================================
sealed class Screen(val route: String, val label: String, val icon: ImageVector) {
    object Dashboard : Screen("dashboard", "Dashboard", Icons.Default.Home)
    object Affordability : Screen("affordability", "Affordability & Loan", Icons.Default.Calculate)
    object PropertyChecker : Screen("property_checker", "Property Checker", Icons.Default.Home)
    object LoanStatus : Screen("status", "AL-AI Status", Icons.Default.Info)
    object Contact : Screen("contact", "Broker Contact", Icons.Default.Person)
    object Payments : Screen("payments", "Payments", Icons.Default.Payment)
    object Support : Screen("support", "Support & Reviews", Icons.Default.SupportAgent)
}

// =============================================================================
//  API models
// =============================================================================
data class PropertyPayload(
    val county: String,
    val sizeSqm: Int,
    val bedrooms: Int,
    val type: String,
    val berRating: String,
    val askingPrice: Int
)

data class ApplicationForm(
    val loanType: String,
    val income: Int,
    val debts: Int,
    val deposit: Int,
    val termYears: Int,
    val propertyValue: Int,
    val adults: Int,
    val children: Int,
    val isFirstTime: Boolean,
    val property: PropertyPayload? = null
)

data class AffordabilityResponse(
    val decision: String,
    val reasons: List<String>
)

data class PropertySpec(
    val county: String,
    val sizeSqm: Int,
    val bedrooms: Int,
    val type: String,
    val berRating: String,
    val askingPrice: Int
)

data class ValuationResponse(val estimatedPrice: Double)

data class AffordabilityIn(
    val income: Int,
    val debts: Int,
    val deposit: Int,
    val propertyValue: Int,
    val termYears: Int
)

data class StressTestCreate(val rateShockBps: Int)

data class ParseListingRequest(val url: String)

data class ParsedListingValues(
    @SerializedName("asking_price") val askingPrice: Int? = null,
    @SerializedName("floor_area_m2") val sizeSqm: Int? = null,
    @SerializedName("bedrooms") val bedrooms: Int? = null,
    @SerializedName("county") val county: String? = null,
    @SerializedName("property_type") val type: String? = null,
    @SerializedName("ber") val berRating: String? = null
)

data class ParsedListingResponse(
    val values: ParsedListingValues? = null,
    val missing: List<String>? = null
)

data class ChatMessage(
    val id: String,
    val senderId: String,
    val senderRole: String,
    val text: String,
    val timestamp: Long
)

data class SupportReplyResponse(
    val category: String,
    val reply: String
)

data class CreatePaymentIntentRequest(val applicationId: String, val purpose: String)
data class CreatePaymentIntentResponse(val clientSecret: String)

// =============================================================================
//  Bank API
// =============================================================================
interface BankApi {
    @GET("/health")
    suspend fun health(): String

    @POST("applications")
    suspend fun createApplication(
        @Header("Authorization") auth: String,
        @Body form: ApplicationForm
    ): Response<Unit>

    @POST("/valuation")
    suspend fun valuation(@Body spec: PropertySpec): ValuationResponse

    @POST("/affordability-estimate")
    suspend fun affordability(@Body input: AffordabilityIn): AffordabilityResponse

    @POST("/applications/{app_id}/deliberate")
    suspend fun deliberate(@Path("app_id") appId: String): String

    @POST("/applications/{app_id}/approve")
    suspend fun approve(@Path("app_id") appId: String): String

    @POST("/applications/{app_id}/decline")
    suspend fun decline(@Path("app_id") appId: String): String

    @GET("/applications/{app_id}/audit-pack")
    suspend fun auditPack(
        @Path("app_id") appId: String,
        @Query("format") format: String = "pdf"
    ): okhttp3.ResponseBody

    @POST("/stress-test")
    suspend fun stressTest(@Body body: StressTestCreate): String

    @POST("/payments/create-intent")
    suspend fun createPaymentIntent(
        @Header("Authorization") auth: String,
        @Body body: CreatePaymentIntentRequest
    ): CreatePaymentIntentResponse

    @POST("/parseListing")
    suspend fun parseListing(
        @Header("Authorization") auth: String,
        @Body body: ParseListingRequest
    ): Response<ParsedListingResponse>

    @GET("/getSupportResponse")
    suspend fun getSupportResponse(
        @Header("Authorization") auth: String,
        @Query("category") category: String
    ): SupportReplyResponse
}

// =============================================================================
//  Retrofit client
// =============================================================================
object RetrofitClient {
    private const val BASE_URL = "https://sd3agroupproject.onrender.com/"

    private val authInterceptor = okhttp3.Interceptor { chain ->
        val token = try {
            FirebaseAuth.getInstance().currentUser
                ?.getIdToken(false)
                ?.result
                ?.token
        } catch (_: Throwable) { null }

        val req = chain.request().newBuilder().apply {
            if (token != null) header("authorization", "Bearer $token")
            header("Accept", "application/json")
        }.build()
        chain.proceed(req)
    }

    private val client: OkHttpClient by lazy {
        val logging = HttpLoggingInterceptor().apply {
            level = HttpLoggingInterceptor.Level.BODY
        }
        OkHttpClient.Builder()
            .addInterceptor(authInterceptor)
            .addInterceptor(logging)
            .connectTimeout(60, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    val api: BankApi by lazy {
        Retrofit.Builder()
            .baseUrl(BASE_URL)
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(BankApi::class.java)
    }
}

// =============================================================================
//  Local model for Loan Status
// =============================================================================
data class LoanStatusView(
    val applicationId: String,
    val ltv: Double,
    val dti: Double,
    val approvalLikelihood: String,
    val status: String,
    val creditMemo: String? = null,
    val underwriterReasoning: String? = null,
    val transactionRef: String? = null
)

// =============================================================================
//  Activity
// =============================================================================
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PaymentConfiguration.init(
            applicationContext,
            "pk_test_51UUIWRCPs2UWh2CjJRtml8dddBIskb7XEL9WpJuxN1AqwqNDwRXVMFPrKrOLNgHUvoZzpkZuWCvGvU9ZFUaCqBW700umcKHdxg"
        )
        enableEdgeToEdge()
        setContent {
            var darkMode by rememberSaveable { mutableStateOf(false) }
            BankTheme(darkTheme = darkMode) {
                MainApp(darkMode = darkMode, onToggleDarkMode = { darkMode = !darkMode })
            }
        }
    }
}

// =============================================================================
//  Root Navigation & Scaffold
// =============================================================================
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainApp(darkMode: Boolean, onToggleDarkMode: () -> Unit) {
    val navController = rememberNavController()

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route
    val isAuthScreen = currentRoute == "login" || currentRoute == "signup"
    val isDashboard = currentRoute == Screen.Dashboard.route

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            if (!isAuthScreen) {
                TopAppBar(
                    title = {
                        Text(
                            text = if (isDashboard) "Dashboard" else "AL Agentic Lender",
                            fontWeight = FontWeight.Bold
                        )
                    },
                    navigationIcon = {
                        if (!isDashboard) {
                            IconButton(onClick = {
                                navController.navigate(Screen.Dashboard.route) {
                                    popUpTo(Screen.Dashboard.route) { inclusive = true }
                                }
                            }) {
                                Icon(
                                    imageVector = Icons.Default.ArrowBack,
                                    contentDescription = "Back to Dashboard"
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        titleContentColor = MaterialTheme.colorScheme.onPrimary,
                        actionIconContentColor = Color.Black
                    ),
                    actions = {
                        IconButton(onClick = onToggleDarkMode) {
                            Icon(
                                imageVector = if (darkMode) Icons.Default.LightMode else Icons.Default.DarkMode,
                                contentDescription = "Toggle theme"
                            )
                        }
                    }
                )
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = "login",
            modifier = Modifier.padding(innerPadding)
        ) {
            composable("login") { LoginScreen(navController) }
            composable("signup") { SignupScreen(navController) }
            composable(Screen.Dashboard.route) { DashboardScreen(navController) }
            composable(Screen.Affordability.route) { Affordability(navController, "Affordability & Loan") }
            composable(Screen.PropertyChecker.route) { FairPriceCheckerScreen(navController) }
            composable(Screen.LoanStatus.route) { LoanStatusScreen(navController) }
            composable(Screen.Payments.route) { PaymentsScreen(navController) }
            composable(Screen.Contact.route) { MessagesScreen(navController) }
            composable(Screen.Support.route) { SupportReviewsScreen(navController) }
        }
    }
}

// =============================================================================
//  Dashboard
// =============================================================================
@Composable
fun DashboardScreen(navController: NavController) {
    val text = MaterialTheme.colorScheme.onBackground
    val primary = MaterialTheme.colorScheme.primary
    val card = MaterialTheme.colorScheme.surface

    val items = listOf(
        Screen.Affordability,
        Screen.PropertyChecker,
        Screen.LoanStatus,
        Screen.Contact,
        Screen.Payments,
        Screen.Support
    )

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Welcome Back", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = text)
        Text("What would you like to do today?", fontSize = 16.sp, color = Color.Gray)
        Spacer(Modifier.height(16.dp))

        items.forEach { screen ->
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(80.dp)
                    .clickable { navController.navigate(screen.route) },
                colors = CardDefaults.cardColors(containerColor = card),
                elevation = CardDefaults.cardElevation(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxSize().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = screen.icon,
                        contentDescription = screen.label,
                        tint = primary,
                        modifier = Modifier.size(32.dp)
                    )
                    Spacer(Modifier.width(16.dp))
                    Text(screen.label, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = text)
                }
            }
        }
    }
}

// =============================================================================
//  Login
// =============================================================================
@Composable
fun LoginScreen(navController: NavController) {
    val text = MaterialTheme.colorScheme.onBackground
    val primary = MaterialTheme.colorScheme.primary
    val onPrimary = MaterialTheme.colorScheme.onPrimary

    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val context = LocalContext.current
    var isLoading by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Default.AccountBalance,
            contentDescription = "Bank Logo",
            tint = primary,
            modifier = Modifier.size(64.dp)
        )
        Spacer(Modifier.height(16.dp))
        Text("AL Agentic Lender", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = text)
        Spacer(Modifier.height(32.dp))

        OutlinedTextField(
            value = email,
            onValueChange = { email = it },
            label = { Text("Email") },
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Password") },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(24.dp))

        Button(
            onClick = {
                if (email.isBlank() || password.isBlank()) {
                    Toast.makeText(context, "Please enter details", Toast.LENGTH_SHORT).show()
                    return@Button
                }
                isLoading = true
                FirebaseAuth.getInstance()
                    .signInWithEmailAndPassword(email.trim(), password)
                    .addOnSuccessListener {
                        isLoading = false
                        Toast.makeText(context, "Login successful", Toast.LENGTH_SHORT).show()
                        navController.navigate(Screen.Dashboard.route) {
                            popUpTo("login") { inclusive = true }
                        }
                    }
                    .addOnFailureListener { e ->
                        isLoading = false
                        Toast.makeText(context, "Login failed: ${e.message}", Toast.LENGTH_LONG).show()
                    }
            },
            colors = ButtonDefaults.buttonColors(containerColor = primary, contentColor = onPrimary),
            modifier = Modifier.fillMaxWidth().height(50.dp),
            enabled = !isLoading
        ) {
            Text(if (isLoading) "Logging in..." else "Login")
        }

        Spacer(Modifier.height(16.dp))

        OutlinedButton(
            onClick = { navController.navigate("signup") },
            modifier = Modifier.fillMaxWidth().height(50.dp)
        ) {
            Text("Sign up", color = primary)
        }
    }
}

// =============================================================================
//  Sign Up
// =============================================================================
@Composable
fun SignupScreen(navController: NavController) {
    val text = MaterialTheme.colorScheme.onBackground
    val primary = MaterialTheme.colorScheme.primary
    val onPrimary = MaterialTheme.colorScheme.onPrimary

    var name by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val context = LocalContext.current
    var isLoading by remember { mutableStateOf(false) }

    val auth = FirebaseAuth.getInstance()
    val db = FirebaseFirestore.getInstance()

    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp).verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Spacer(Modifier.height(24.dp))
        Icon(
            imageVector = Icons.Default.AccountBalance,
            contentDescription = "Bank Logo",
            tint = primary,
            modifier = Modifier.size(64.dp)
        )
        Spacer(Modifier.height(16.dp))
        Text("Create Account", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = text)
        Spacer(Modifier.height(32.dp))

        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("Full Name") },
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = email,
            onValueChange = { email = it },
            label = { Text("Email") },
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(16.dp))
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text("Password (min 6 chars)") },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(24.dp))

        Button(
            onClick = {
                if (email.isBlank() || password.isBlank() || name.isBlank()) {
                    Toast.makeText(context, "Please fill all fields", Toast.LENGTH_SHORT).show()
                    return@Button
                }
                isLoading = true

                auth.createUserWithEmailAndPassword(email.trim(), password)
                    .addOnSuccessListener { result ->
                        val uid = result.user?.uid
                        if (uid != null) {
                            val userData = hashMapOf(
                                "name" to name,
                                "email" to email.trim(),
                                "role" to "borrower",
                                "createdAt" to com.google.firebase.Timestamp.now(),
                                "assignedBrokerId" to null
                            )
                            db.collection("users").document(uid).set(userData)
                                .addOnSuccessListener {
                                    isLoading = false
                                    Toast.makeText(context, "Account created!", Toast.LENGTH_SHORT).show()
                                    navController.navigate(Screen.Dashboard.route) {
                                        popUpTo("login") { inclusive = true }
                                    }
                                }
                                .addOnFailureListener { e ->
                                    isLoading = false
                                    Toast.makeText(context, "Database error: ${e.message}", Toast.LENGTH_LONG).show()
                                }
                        }
                    }
                    .addOnFailureListener { e ->
                        isLoading = false
                        Toast.makeText(context, "Signup failed: ${e.message}", Toast.LENGTH_LONG).show()
                    }
            },
            colors = ButtonDefaults.buttonColors(containerColor = primary, contentColor = onPrimary),
            modifier = Modifier.fillMaxWidth().height(50.dp),
            enabled = !isLoading
        ) {
            Text(if (isLoading) "Creating account..." else "Sign Up")
        }

        Spacer(Modifier.height(16.dp))
        TextButton(onClick = { navController.popBackStack() }) {
            Text("Already have an account? Log in", color = primary)
        }
    }
}

// =============================================================================
// Custom Feature
// =============================================================================

private val SUPPORTED_LISTING_SITES = listOf("daft.ie")

private fun isSupportedListingUrl(raw: String): Boolean {
    val url = raw.trim().lowercase()
    if (!url.startsWith("http://") && !url.startsWith("https://")) return false
    return SUPPORTED_LISTING_SITES.any { url.contains(it) }
}

@Composable
fun ListingImportSection(onParsed: (ParsedListingValues) -> Unit) {
    val primary = MaterialTheme.colorScheme.primary

    var showImport by remember { mutableStateOf(true) }
    var link by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    if (!showImport) {
        OutlinedButton(
            onClick = { showImport = true; error = null },
            modifier = Modifier.fillMaxWidth().height(48.dp)
        ) { Text("Import from Listing (Daft.ie)", color = primary) }
        Spacer(Modifier.height(16.dp))
        return
    }

    Column(Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = link,
            onValueChange = { link = it; error = null },
            label = { Text("Daft.ie listing link") },
            placeholder = { Text("https://www.daft.ie/for-sale/...") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))

        error?.let {
            Text(it, color = Color.Red, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
        }

        OutlinedButton(
            onClick = {
                val trimmed = link.trim()
                if (trimmed.isEmpty()) { error = "Enter a listing link"; return@OutlinedButton }
                if (!BankLogic.isSupportedListingUrl(trimmed)) {
                    error = "Enter a valid link from Daft.ie"; return@OutlinedButton
                }
                if (isLoading) return@OutlinedButton

                scope.launch {
                    isLoading = true
                    error = null
                    try {
                        val token = FirebaseAuth.getInstance().currentUser
                            ?.getIdToken(false)?.await()?.token
                        val res = RetrofitClient.api.parseListing(
                            auth = "Bearer ${token ?: ""}",
                            body = ParseListingRequest(trimmed)
                        )

                        if (res.isSuccessful && res.body() != null) {
                            val values = res.body()!!.values
                            val nothingRead = values == null || (
                                    values.county == null && values.sizeSqm == null &&
                                            values.bedrooms == null && values.type == null &&
                                            values.berRating == null && values.askingPrice == null
                                    )

                            if (nothingRead) {
                                error = "Nothing could be read from that listing — fill in the fields below"
                            } else {
                                onParsed(values!!)
                                showImport = false
                                link = ""
                            }
                        } else {
                            error = when {
                                res.code() == 503 -> "Listing import is unavailable right now — fill in the fields below"
                                else -> "Could not read listing — fill in the fields below"
                            }
                        }
                    } catch (e: Exception) {
                        error = "No connection — try again when online"
                    } finally {
                        isLoading = false
                    }
                }
            },
            enabled = !isLoading,
            modifier = Modifier.fillMaxWidth().height(48.dp)
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    color = primary,
                    strokeWidth = 2.dp
                )
                Spacer(Modifier.width(8.dp))
                Text("Reading listing...")
            } else {
                Text("Import", color = primary)
            }
        }
    }
    Spacer(Modifier.height(16.dp))
}

// =============================================================================
//  Affordability
// =============================================================================
@Composable
fun Affordability(navController: NavController, title: String) {
    val text = MaterialTheme.colorScheme.onBackground
    val primary = MaterialTheme.colorScheme.primary
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val card = MaterialTheme.colorScheme.surface

    var income by remember { mutableStateOf("") }
    var monthlyDebt by remember { mutableStateOf("") }
    var deposit by remember { mutableStateOf("") }
    var propertyValue by remember { mutableStateOf("") }
    var term by remember { mutableStateOf("30") }
    var isFirstTimeBuyer by remember { mutableStateOf(true) }
    var numAdults by remember { mutableStateOf("1") }
    var numChildren by remember { mutableStateOf("0") }

    var county by remember { mutableStateOf(COUNTIES.first()) }
    var sizeSqm by remember { mutableStateOf("") }
    var bedrooms by remember { mutableStateOf("") }
    var propertyType by remember { mutableStateOf(PROPERTY_TYPES.first()) }
    var ber by remember { mutableStateOf(BER_VALUES.first()) }

    var isChecking by remember { mutableStateOf(false) }
    var isSubmitting by remember { mutableStateOf(false) }
    var responseText by remember { mutableStateOf<String?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        Spacer(Modifier.height(16.dp))
        Text(title, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = text)
        Spacer(Modifier.height(16.dp))
        Text("Household Details", fontWeight = FontWeight.Bold, color = primary)
        Spacer(Modifier.height(8.dp))

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = numAdults, onValueChange = { numAdults = it },
                label = { Text("Adults") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = numChildren, onValueChange = { numChildren = it },
                label = { Text("Children") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(8.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = isFirstTimeBuyer, onCheckedChange = { isFirstTimeBuyer = it })
            Text("First-Time Buyer", color = text)
        }

        Spacer(Modifier.height(16.dp))
        Text("Financials", fontWeight = FontWeight.Bold, color = primary)
        Spacer(Modifier.height(8.dp))

        OutlinedTextField(
            value = income, onValueChange = { income = it },
            label = { Text("Gross Yearly Income (€)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = monthlyDebt, onValueChange = { monthlyDebt = it },
            label = { Text("Monthly Debts (€)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = deposit, onValueChange = { deposit = it },
            label = { Text("Deposit (€)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = propertyValue, onValueChange = { propertyValue = it },
            label = { Text("Property Value / Asking Price (€)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = term, onValueChange = { term = it },
            label = { Text("Mortgage Term (Years)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(16.dp))
        Text("Property Details", fontWeight = FontWeight.Bold, color = primary)
        Spacer(Modifier.height(8.dp))

        Spacer(Modifier.height(16.dp))

        ListingImportSection { p ->
            p.county?.let { c -> COUNTIES.find { it.equals(c, true) }?.let { county = it } }
            p.sizeSqm?.let { sizeSqm = it.toString() }
            p.bedrooms?.let { bedrooms = it.toString() }
            p.type?.let { raw ->
                val t = raw.trim().lowercase()
                val mapped = when {
                    t == "any property" || t == "site" -> null
                    t == "house" -> "Detached"
                    t.contains("semi") -> "Semi-D"
                    t.contains("detached") -> "Detached"
                    t.contains("terrace") || t.contains("townhouse") -> "Terraced"
                    t.contains("apartment") || t.contains("studio") || t.contains("flat") -> "Apartment"
                    t.contains("bungalow") -> "Bungalow"
                    t.contains("duplex") -> "Duplex"
                    else -> PROPERTY_TYPES.find { it.equals(raw, true) }
                }
                mapped?.let { propertyType = it }
            }
            p.berRating?.let { b -> BER_VALUES.find { it.equals(b, true) }?.let { ber = it } }
            p.askingPrice?.let { propertyValue = it.toString() }
        }
        CustomDropdown("County", county, COUNTIES, { county = it })
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = sizeSqm, onValueChange = { sizeSqm = it },
            label = { Text("Floor area (m²)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = bedrooms, onValueChange = { bedrooms = it },
            label = { Text("Bedrooms") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        CustomDropdown("Property Type", propertyType, PROPERTY_TYPES, { propertyType = it })
        Spacer(Modifier.height(8.dp))
        CustomDropdown("BER Rating", ber, BER_VALUES, { ber = it })

        Spacer(Modifier.height(24.dp))

        errorMsg?.let {
            Text(it, color = Color.Red, fontSize = 14.sp)
            Spacer(Modifier.height(8.dp))
        }

        responseText?.let { raw ->
            val isPass = raw.contains("Pass", ignoreCase = true)
            Card(
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                colors = CardDefaults.cardColors(containerColor = card),
                elevation = CardDefaults.cardElevation(4.dp)
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("Affordability Result", fontWeight = FontWeight.Bold, color = text)
                    Spacer(Modifier.height(8.dp))

                    if (isPass) {
                        Text(
                            "Pass",
                            color = Color(0xFF2E7D32),
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold
                        )
                    } else {
                        Text(
                            "Fail",
                            color = Color.Red,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold
                        )
                        val reasons = raw.substringAfter("\n\n").split("\n")
                        reasons.forEach { reason ->
                            if (reason.isNotBlank()) {
                                Text(reason, color = text, fontSize = 14.sp)
                                Spacer(Modifier.height(4.dp))
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        Button(
            onClick = {
                val incomeInt = income.toIntOrNull()
                val debtInt = monthlyDebt.toIntOrNull() ?: 0
                val depositInt = deposit.toIntOrNull()
                val propValInt = propertyValue.toIntOrNull()
                val termInt = term.toIntOrNull() ?: 30

                if (incomeInt == null || depositInt == null || propValInt == null) {
                    errorMsg = "Please fill all financial fields correctly."
                    return@Button
                }

                errorMsg = null
                scope.launch {
                    isChecking = true
                    try {
                        val res = RetrofitClient.api.affordability(
                            AffordabilityIn(incomeInt, debtInt, depositInt, propValInt, termInt)
                        )
                        responseText = if (res.decision.equals("PASS", ignoreCase = true)) "Pass"
                        else "Decision: ${res.decision}\n\n" + res.reasons.joinToString("\n")
                    } catch (e: Exception) {
                        errorMsg = "API error: ${e.message}"
                    } finally {
                        isChecking = false
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().height(50.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = primary,
                contentColor = onPrimary
            ),
            enabled = !isChecking
        ) {
            Text(if (isChecking) "Checking..." else "Check Affordability")
        }

        Spacer(Modifier.height(8.dp))

        Button(
            onClick = {
                val incomeInt = income.toIntOrNull()
                val debtInt = monthlyDebt.toIntOrNull() ?: 0
                val depositInt = deposit.toIntOrNull()
                val propValInt = propertyValue.toIntOrNull()
                val termInt = term.toIntOrNull() ?: 30
                val adultsInt = numAdults.toIntOrNull() ?: 1
                val childrenInt = numChildren.toIntOrNull() ?: 0
                val sizeVal = sizeSqm.toIntOrNull()
                val bedVal = bedrooms.toIntOrNull()

                when {
                    incomeInt == null || depositInt == null || propValInt == null -> {
                        errorMsg = "Please fill all financial fields correctly."; return@Button
                    }

                    sizeVal == null || sizeVal <= 0 -> {
                        errorMsg = "Floor area must be a positive number"; return@Button
                    }

                    bedVal == null || bedVal < 0 -> {
                        errorMsg = "Bedrooms must be 0 or more"; return@Button
                    }
                }

                errorMsg = null
                scope.launch {
                    isSubmitting = true
                    try {
                        val property = PropertyPayload(
                            county, sizeVal!!, bedVal!!, propertyType, ber, propValInt!!
                        )
                        val form = ApplicationForm(
                            loanType = "Mortgage",
                            income = incomeInt!!,
                            debts = debtInt,
                            deposit = depositInt!!,
                            termYears = termInt.coerceIn(1, 40),
                            propertyValue = propValInt,
                            adults = adultsInt,
                            children = childrenInt,
                            isFirstTime = isFirstTimeBuyer,
                            property = property
                        )
                        val token =
                            FirebaseAuth.getInstance().currentUser!!.getIdToken(false).await().token
                        val res = RetrofitClient.api.createApplication("Bearer $token", form)
                        if (res.isSuccessful) {
                            Toast.makeText(context, "Application submitted", Toast.LENGTH_LONG)
                                .show()
                        } else {
                            errorMsg = "Submit failed (${res.code()}): ${res.errorBody()?.string()}"
                        }
                    } catch (e: Exception) {
                        errorMsg = "Error: ${e.message}"
                    } finally {
                        isSubmitting = false
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().height(50.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = primary,
                contentColor = onPrimary
            ),
            enabled = !isSubmitting
        ) {
            Text(if (isSubmitting) "Submitting..." else "Submit Full Application")
        }
    }
}

// =============================================================================
//  Fair Price Checker
// =============================================================================
private val BER_VALUES = listOf("A1", "A2", "A3", "B1", "B2", "B3", "C1", "C2", "C3", "D1", "D2", "E1", "E2", "F", "G")
private val PROPERTY_TYPES = listOf("Semi-D", "Detached", "Terraced", "Apartment", "Bungalow", "Duplex")
private val COUNTIES = listOf(
    "Carlow", "Cavan", "Clare", "Cork", "Donegal", "Dublin", "Galway",
    "Kerry", "Kildare", "Kilkenny", "Laois", "Leitrim", "Limerick",
    "Longford", "Louth", "Mayo", "Meath", "Monaghan", "Offaly",
    "Roscommon", "Sligo", "Tipperary", "Waterford", "Westmeath",
    "Wexford", "Wicklow"
)

@Composable
fun FairPriceCheckerScreen(navController: NavController) {
    val text = MaterialTheme.colorScheme.onBackground
    val primary = MaterialTheme.colorScheme.primary
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val card = MaterialTheme.colorScheme.surface

    var county by remember { mutableStateOf(COUNTIES.first()) }
    var sizeSqm by remember { mutableStateOf("") }
    var bedrooms by remember { mutableStateOf("") }
    var propertyType by remember { mutableStateOf(PROPERTY_TYPES.first()) }
    var ber by remember { mutableStateOf(BER_VALUES.first()) }
    var askingPrice by remember { mutableStateOf("") }

    var isLoading by remember { mutableStateOf(false) }
    var estimate by remember { mutableStateOf<Double?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        Spacer(Modifier.height(16.dp))
        Text("Fair Price Checker", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = text)
        Spacer(Modifier.height(16.dp))

        ListingImportSection { p ->
            p.county?.let { c -> COUNTIES.find { it.equals(c, true) }?.let { county = it } }
            p.sizeSqm?.let { sizeSqm = it.toString() }
            p.bedrooms?.let { bedrooms = it.toString() }
            p.type?.let { raw ->
                val t = raw.trim().lowercase()
                val mapped = when {
                    t == "any property" || t == "site" -> null
                    t == "house" -> "Detached"
                    t.contains("semi") -> "Semi-D"
                    t.contains("detached") -> "Detached"
                    t.contains("terrace") || t.contains("townhouse") -> "Terraced"
                    t.contains("apartment") || t.contains("studio") || t.contains("flat") -> "Apartment"
                    t.contains("bungalow") -> "Bungalow"
                    t.contains("duplex") -> "Duplex"
                    else -> PROPERTY_TYPES.find { it.equals(raw, true) }
                }
                mapped?.let { propertyType = it }
            }
            p.berRating?.let { b -> BER_VALUES.find { it.equals(b, true) }?.let { ber = it } }
            p.askingPrice?.let { askingPrice = it.toString() }
        }

        CustomDropdown("County", county, COUNTIES, { county = it })
        Spacer(Modifier.height(8.dp))

        OutlinedTextField(
            value = sizeSqm, onValueChange = { sizeSqm = it },
            label = { Text("Floor area (m²)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))

        OutlinedTextField(
            value = bedrooms, onValueChange = { bedrooms = it },
            label = { Text("Bedrooms") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))

        CustomDropdown("Property Type", propertyType, PROPERTY_TYPES, { propertyType = it })
        Spacer(Modifier.height(8.dp))

        CustomDropdown("BER Rating", ber, BER_VALUES, { ber = it })
        Spacer(Modifier.height(8.dp))

        OutlinedTextField(
            value = askingPrice, onValueChange = { askingPrice = it },
            label = { Text("Asking price (€)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(16.dp))
        errorMsg?.let {
            Text(it, color = Color.Red, fontSize = 14.sp)
            Spacer(Modifier.height(8.dp))
        }

        Button(
            onClick = {
                val sizeVal = sizeSqm.toIntOrNull()
                val bedVal = bedrooms.toIntOrNull()
                val askVal = askingPrice.toIntOrNull()

                when {
                    sizeVal == null || sizeVal <= 0 -> { errorMsg = "Floor area must be a positive number"; return@Button }
                    bedVal == null || bedVal < 0 -> { errorMsg = "Bedrooms must be 0 or more"; return@Button }
                    askVal == null || askVal <= 0 -> { errorMsg = "Asking price must be a positive number"; return@Button }
                }
                errorMsg = null
                scope.launch {
                    isLoading = true
                    estimate = null
                    try {
                        val response = RetrofitClient.api.valuation(
                            PropertySpec(county, sizeVal!!, bedVal!!, propertyType, ber, askVal!!)
                        )
                        estimate = response.estimatedPrice
                    } catch (e: Exception) {
                        errorMsg = "Valuation failed: ${e.message}"
                    } finally {
                        isLoading = false
                    }
                }
            },
            enabled = !isLoading,
            modifier = Modifier.fillMaxWidth().height(50.dp),
            colors = ButtonDefaults.buttonColors(containerColor = primary, contentColor = onPrimary)
        ) {
            Text(if (isLoading) "Checking..." else "Check Price")
        }

        Spacer(Modifier.height(24.dp))

        estimate?.let { est ->
            val asking = askingPrice.toDoubleOrNull() ?: 0.0
            val diffPct = if (est > 0) ((asking - est) / est) * 100.0 else 0.0
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = card),
                elevation = CardDefaults.cardElevation(4.dp)
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("Estimated Value", color = text)
                    Text("€%,.0f".format(est), fontSize = 32.sp, fontWeight = FontWeight.Bold, color = primary)
                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Asking price", color = text)
                        Text("€%,.0f".format(asking), color = text)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Difference", color = text)
                        val sign = if (diffPct >= 0) "+" else ""
                        Text(
                            "$sign%.1f%% vs estimate".format(diffPct),
                            color = if (diffPct > 10) Color.Red else primary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

// =============================================================================
//  Payments
// =============================================================================
@Composable
fun PaymentsScreen(navController: NavController) {
    val text = MaterialTheme.colorScheme.onBackground
    val primary = MaterialTheme.colorScheme.primary
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val card = MaterialTheme.colorScheme.surface

    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var pendingPayments by remember { mutableStateOf<List<com.google.firebase.firestore.DocumentSnapshot>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var payingAppId by remember { mutableStateOf<String?>(null) }

    val uid = FirebaseAuth.getInstance().currentUser?.uid

    val paymentSheet = PaymentSheet.Builder { result ->
        payingAppId = null
        when (result) {
            is PaymentSheetResult.Completed ->
                Toast.makeText(context, "Payment successful", Toast.LENGTH_SHORT).show()
            is PaymentSheetResult.Canceled ->
                Toast.makeText(context, "Payment cancelled", Toast.LENGTH_SHORT).show()
            is PaymentSheetResult.Failed ->
                Toast.makeText(context, "Payment failed: ${result.error.message}", Toast.LENGTH_LONG).show()
        }
    }.build()

    DisposableEffect(uid) {
        if (uid == null) {
            isLoading = false
            errorMsg = "Not logged in"
            return@DisposableEffect onDispose { }
        }

        val registration = FirebaseFirestore.getInstance()
            .collection("payments")
            .whereEqualTo("userId", uid)
            .whereEqualTo("status", "pending")
            .addSnapshotListener { snapshot, e ->
                isLoading = false
                if (e != null) {
                    errorMsg = "Error loading payments: ${e.message}"
                    return@addSnapshotListener
                }
                pendingPayments = snapshot?.documents.orEmpty()
            }
        onDispose { registration.remove() }
    }

    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        Spacer(Modifier.height(16.dp))
        Text("Pending Fees", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = text)
        Spacer(Modifier.height(24.dp))

        errorMsg?.let {
            Text(it, color = Color.Red)
            Spacer(Modifier.height(16.dp))
        }

        if (isLoading) {
            Text("Loading payments...", color = text)
        } else if (pendingPayments.isEmpty()) {
            Text("No pending payments! You're all caught up.", color = text)
        } else {
            pendingPayments.forEach { doc ->
                val appId = doc.getString("applicationId") ?: "—"
                val amount = doc.getLong("amount")?.toInt() ?: 0
                val purpose = doc.getString("purpose") ?: "Fee"

                Card(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                    colors = CardDefaults.cardColors(containerColor = card),
                    elevation = CardDefaults.cardElevation(4.dp)
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Application", color = text)
                            Text("#$appId", color = text)
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(purpose.replace("_", " "), color = text)
                            Text("€%.2f".format(amount / 100.0), fontWeight = FontWeight.Bold, color = primary)
                        }

                        Spacer(Modifier.height(16.dp))

                        Button(
                            onClick = {
                                payingAppId = appId
                                scope.launch {
                                    try {
                                        val token = FirebaseAuth.getInstance().currentUser?.getIdToken(false)?.await()?.token
                                            ?: return@launch
                                        val response = RetrofitClient.api.createPaymentIntent(
                                            "Bearer $token",
                                            CreatePaymentIntentRequest(appId, purpose)
                                        )
                                        paymentSheet.presentWithPaymentIntent(
                                            paymentIntentClientSecret = response.clientSecret,
                                            configuration = PaymentSheet.Configuration("AL Agentic Lender")
                                        )
                                    } catch (e: Exception) {
                                        payingAppId = null
                                        Toast.makeText(context, "Error: ${e.message}", Toast.LENGTH_LONG).show()
                                    }
                                }
                            },
                            enabled = payingAppId == null,
                            modifier = Modifier.fillMaxWidth().height(40.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = primary, contentColor = onPrimary)
                        ) {
                            Text(
                                if (payingAppId == appId) "Opening payment..."
                                else "Pay €%.2f".format(amount / 100.0)
                            )
                        }
                    }
                }
            }
        }
    }
}

// =============================================================================
//  Loan Status
// =============================================================================
private val STATUS_STEPS = listOf(
    "Applied", "AI Deliberated", "Underwriter Approved", "Funded", "Closed"
)

@Composable
fun LoanStatusScreen(navController: NavController) {
    val text = MaterialTheme.colorScheme.onBackground
    val primary = MaterialTheme.colorScheme.primary
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val card = MaterialTheme.colorScheme.surface

    var loan by remember { mutableStateOf<LoanStatusView?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }

    val uid = FirebaseAuth.getInstance().currentUser?.uid
    val applicationId = loan?.applicationId

    DisposableEffect(uid) {
        if (uid == null) {
            loading = false
            error = "No application"
            return@DisposableEffect onDispose { }
        }

        val registration = FirebaseFirestore.getInstance()
            .collection("applications")
            .whereEqualTo("borrowerId", uid)
            .addSnapshotListener { snapshot, e ->
                loading = false
                if (e != null) {
                    error = "No connection"
                    return@addSnapshotListener
                }
                val doc = snapshot?.documents?.maxByOrNull {
                    it.getTimestamp("createdAt")?.seconds ?: 0L
                }
                if (doc == null) {
                    error = "No application"
                    loan = null
                    return@addSnapshotListener
                }

                error = null
                val income = doc.getDouble("income") ?: 0.0
                val debts = doc.getDouble("debts") ?: 0.0
                val declined = doc.getString("decision").equals("Decline", true)

                loan = LoanStatusView(
                    applicationId = doc.id,
                    ltv = doc.getDouble("ltv") ?: 0.0,
                    dti = doc.getDouble("dti")
                        ?: if (income > 0) Math.round(debts * 12 / income * 1000) / 10.0 else 0.0,
                    approvalLikelihood = doc.getString("approvalLikelihood")
                        ?: if (declined) "Low" else "Pending",
                    status = if (declined) "Declined" else doc.getString("status") ?: "Applied",
                    creditMemo = doc.getString("creditMemo"),
                    underwriterReasoning = doc.getString("underwriterReasoning"),
                    transactionRef = doc.getString("transactionRef")
                )
            }
        onDispose { registration.remove() }
    }

    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        Spacer(Modifier.height(16.dp))
        Text("My Loan", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = text)
        Text("Application #${applicationId ?: "—"}", fontSize = 12.sp, color = Color.Gray)

        Spacer(Modifier.height(16.dp))

        when {
            loading && loan == null -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = primary)
            }

            error == "No application" -> {
                Text("You don't have an application yet.", color = text)
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { navController.navigate(Screen.Affordability.route) },
                    colors = ButtonDefaults.buttonColors(containerColor = primary, contentColor = onPrimary)
                ) { Text("Start Application") }
            }

            error == "No connection" && loan == null -> {
                Text("No connection. Retrying when online…", color = text)
            }

            loan != null -> {
                val l = loan!!

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatTile("LTV", "${l.ltv.toInt()}%", Modifier.weight(1f))
                    StatTile("DTI", "${l.dti}%", Modifier.weight(1f))
                }

                Spacer(Modifier.height(48.dp))
                Text("Status", fontWeight = FontWeight.Bold, color = text)
                Spacer(Modifier.height(8.dp))

                val currentIdx = if (l.status == "Declined") 1
                else STATUS_STEPS.indexOf(l.status).let { if (it == -1) 0 else it }
                STATUS_STEPS.forEachIndexed { idx, step ->
                    val done = idx <= currentIdx
                    val isCurrent = idx == currentIdx
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(16.dp)
                                .clip(RoundedCornerShape(50))
                                .background(if (done) primary else text.copy(alpha = 0.2f))
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(step, color = text, fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal)
                    }
                    if (idx < STATUS_STEPS.lastIndex) {
                        Box(
                            modifier = Modifier
                                .padding(start = 7.dp)
                                .width(2.dp)
                                .height(20.dp)
                                .background(if (idx < currentIdx) primary else text.copy(alpha = 0.2f))
                        )
                    }
                }

                if (!l.underwriterReasoning.isNullOrBlank()) {
                    Spacer(Modifier.height(12.dp))
                    val cleaned = l.underwriterReasoning!!
                        .replace("**", "")
                        .replace("###", "")
                        .replace("---", "")
                        .replace("\r\n", "\n")
                        .trim()
                    val nonEmpty = cleaned.lines().filter { it.isNotBlank() }
                    val hasMore = nonEmpty.size > 3
                    var expanded by remember { mutableStateOf(false) }

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = card),
                        elevation = CardDefaults.cardElevation(2.dp)
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Text(
                                text = "Underwriter Reasoning",
                                fontWeight = FontWeight.Bold,
                                color = primary
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = if (expanded) cleaned else nonEmpty.take(3).joinToString("\n"),
                                color = text,
                                fontSize = 14.sp,
                                lineHeight = 20.sp
                            )
                            if (hasMore) {
                                Spacer(Modifier.height(8.dp))
                                TextButton(onClick = { expanded = !expanded }) {
                                    Text(
                                        text = if (expanded) "Show less" else "Read full reasoning",
                                        color = primary,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }

                if (!l.creditMemo.isNullOrBlank()) {
                    Spacer(Modifier.height(12.dp))
                    val isDecline = l.status == "Declined"
                    val cleaned = l.creditMemo!!
                        .replace("**", "")
                        .replace("###", "")
                        .replace("---", "")
                        .replace("\r\n", "\n")
                        .trim()
                    val nonEmpty = cleaned.lines().filter { it.isNotBlank() }
                    val hasMore = nonEmpty.size > 3
                    var expanded by remember { mutableStateOf(false) }

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = card),
                        elevation = CardDefaults.cardElevation(2.dp)
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Text(
                                text = if (isDecline) "Decline Reason" else "Credit Memo",
                                fontWeight = FontWeight.Bold,
                                color = if (isDecline) Color.Red else primary
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = if (expanded) cleaned else nonEmpty.take(3).joinToString("\n"),
                                color = text,
                                fontSize = 14.sp,
                                lineHeight = 20.sp
                            )
                            if (hasMore) {
                                Spacer(Modifier.height(8.dp))
                                TextButton(onClick = { expanded = !expanded }) {
                                    Text(
                                        text = if (expanded) "Show less" else "Read full reasoning",
                                        color = primary,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(24.dp))

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = card)
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Transaction reference", fontSize = 12.sp, color = Color.Gray)
                        if ((l.status == "Funded" || l.status == "Closed") && !l.transactionRef.isNullOrBlank()) {
                            Text(l.transactionRef, color = primary, fontWeight = FontWeight.Bold)
                        } else {
                            Text("Shown once funded", color = Color.Gray)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatTile(label: String, value: String, modifier: Modifier = Modifier) {
    val primary = MaterialTheme.colorScheme.primary
    val card = MaterialTheme.colorScheme.surface

    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = card),
        elevation = CardDefaults.cardElevation(2.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(label, fontSize = 12.sp, color = Color.Gray)
            Text(value, fontSize = 28.sp, fontWeight = FontWeight.Bold, color = primary)
        }
    }
}

// =============================================================================
//  Messages
// =============================================================================
@Composable
fun MessagesScreen(navController: NavController) {
    val text = MaterialTheme.colorScheme.onBackground
    val primary = MaterialTheme.colorScheme.primary
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val card = MaterialTheme.colorScheme.surface

    val uid = FirebaseAuth.getInstance().currentUser?.uid
    val db = FirebaseFirestore.getInstance()
    val scope = rememberCoroutineScope()

    var applicationId by remember { mutableStateOf<String?>(null) }
    var conversationId by remember { mutableStateOf<String?>(null) }
    var brokerId by remember { mutableStateOf<String?>(null) }
    var brokerName by remember { mutableStateOf("Broker") }
    var messages by remember { mutableStateOf<List<ChatMessage>>(emptyList()) }
    var draft by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var sending by remember { mutableStateOf(false) }

    DisposableEffect(uid) {
        if (uid == null) {
            loading = false
            error = "Not logged in"
            return@DisposableEffect onDispose { }
        }

        val appReg = db.collection("applications")
            .whereEqualTo("borrowerId", uid)
            .addSnapshotListener { snap, e ->
                if (e != null) {
                    loading = false
                    error = "App load error: ${e.message}"
                    return@addSnapshotListener
                }

                val appDoc = snap?.documents?.maxByOrNull {
                    it.getTimestamp("createdAt")?.seconds ?: 0L
                }

                if (appDoc == null) {
                    loading = false
                    applicationId = null
                    conversationId = null
                    brokerId = null
                    messages = emptyList()
                    return@addSnapshotListener
                }

                applicationId = appDoc.id
                val bId = appDoc.getString("assignedBrokerId")
                    ?: appDoc.getString("brokerId")
                    ?: appDoc.getString("assignedBroker")
                brokerId = bId

                if (bId != null) {
                    db.collection("users").document(bId).get()
                        .addOnSuccessListener { u -> brokerName = u.getString("name") ?: "Broker" }
                        .addOnFailureListener { brokerName = "Broker" }
                }

                db.collection("conversations")
                    .whereArrayContains("participants", uid)
                    .get()
                    .addOnSuccessListener { convSnap ->
                        val convDoc = convSnap.documents.firstOrNull {
                            it.getString("applicationID") == appDoc.id
                        } ?: convSnap.documents.firstOrNull()

                        if (convDoc != null) {
                            val cid = convDoc.id
                            val existing = (convDoc.get("participants") as? List<*>)
                                ?.mapNotNull { it as? String } ?: emptyList()
                            val updates = mutableMapOf<String, Any>()
                            if (!existing.contains(uid) || (bId != null && !existing.contains(bId))) {
                                val toAdd = mutableListOf(uid)
                                if (bId != null) toAdd.add(bId)
                                updates["participants"] = FieldValue.arrayUnion(*toAdd.toTypedArray())
                            }
                            if ((convDoc.getString("applicationID") ?: "").isBlank()) {
                                updates["applicationID"] = appDoc.id
                            }
                            if (updates.isNotEmpty()) {
                                db.collection("conversations").document(cid).update(updates)
                                    .addOnCompleteListener { loading = false; conversationId = cid }
                            } else {
                                loading = false
                                conversationId = cid
                            }
                        } else {
                            loading = false
                            conversationId = null
                        }
                    }
                    .addOnFailureListener { e ->
                        loading = false
                        error = "Conv load error: ${e.message}"
                    }
            }

        onDispose { appReg.remove() }
    }

    DisposableEffect(conversationId) {
        val cid = conversationId
        if (cid == null) {
            messages = emptyList()
            return@DisposableEffect onDispose { }
        }

        val reg = db.collection("conversations").document(cid)
            .collection("messages")
            .orderBy("sentAt")
            .addSnapshotListener { snap, e ->
                if (e != null) {
                    error = "Msg load error: ${e.message}"
                    return@addSnapshotListener
                }
                messages = snap?.documents.orEmpty().map { d ->
                    val ts = d.getTimestamp("sentAt")?.seconds?.times(1000)
                        ?: d.getLong("sentAt")
                        ?: 0L
                    ChatMessage(
                        id = d.id,
                        senderId = d.getString("senderID") ?: "",
                        senderRole = d.getString("senderRole") ?: "",
                        text = d.getString("text") ?: "",
                        timestamp = ts
                    )
                }
            }
        onDispose { reg.remove() }
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        if (!loading && applicationId == null) {
            Text("You don't have an application yet.", color = text)
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { navController.navigate(Screen.Affordability.route) },
                colors = ButtonDefaults.buttonColors(containerColor = primary, contentColor = onPrimary)
            ) { Text("Go to Application Form") }
            return@Column
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = card),
            elevation = CardDefaults.cardElevation(2.dp)
        ) {
            Column(Modifier.padding(12.dp)) {
                Text("Broker: $brokerName", fontWeight = FontWeight.Bold, color = text)
                Text("Application #${applicationId ?: "—"}", fontSize = 12.sp, color = Color.Gray)
            }
        }

        Spacer(Modifier.height(12.dp))

        Column(
            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (loading) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = primary)
                }
            } else if (messages.isEmpty()) {
                Text(
                    "No messages yet. Send a message to start the conversation.",
                    color = Color.Gray,
                    fontSize = 13.sp
                )
            } else {
                messages.forEach { m ->
                    val mine = m.senderId == uid
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start
                    ) {
                        Column(horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
                            Box(
                                Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (mine) Color(0xFFD6E4FF) else Color(0xFFEEEEEE))
                                    .padding(10.dp)
                            ) {
                                Text(m.text, color = Color.Black)
                            }
                            val timeText = remember(m.timestamp) {
                                if (m.timestamp <= 0L) return@remember ""
                                val now = System.currentTimeMillis()
                                val fmt = if (Math.abs(now - m.timestamp) < 24 * 60 * 60 * 1000L) {
                                    "HH:mm"
                                } else {
                                    "dd MMM HH:mm"
                                }
                                java.text.SimpleDateFormat(fmt, java.util.Locale.getDefault())
                                    .format(java.util.Date(m.timestamp))
                            }

                            if (timeText.isNotEmpty()) {
                                Text(
                                    text = timeText,
                                    fontSize = 10.sp,
                                    color = Color.Gray
                                )
                            }
                        }
                    }
                }
            }
        }

        error?.let {
            Text(it, color = Color.Red, fontSize = 12.sp)
            Spacer(Modifier.height(4.dp))
        }

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it.take(1000) },
                placeholder = { Text("Type a message...") },
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = {
                    val textMsg = draft.trim()
                    val appId = applicationId
                    if (appId == null) { error = "You need an application before messaging"; return@Button }
                    if (textMsg.isEmpty()) { error = "Message cannot be empty"; return@Button }
                    if (textMsg.length > 1000) { error = "Max 1000 characters"; return@Button }
                    if (sending) return@Button
                    sending = true
                    error = null

                    scope.launch {
                        try {
                            val now = com.google.firebase.Timestamp.now()
                            var cid = conversationId

                            if (cid == null) {
                                val ref = db.collection("conversations").document()
                                val parts = listOfNotNull(uid, brokerId)
                                ref.set(mapOf(
                                    "applicationID" to appId,
                                    "conversationID" to "conversation_${ref.id.take(6)}",
                                    "participants" to parts,
                                    "lastMessage" to textMsg,
                                    "lastMessageAt" to now,
                                    "createdAt" to now
                                )).await()
                                cid = ref.id
                                conversationId = cid
                            }

                            val msgRef = db.collection("conversations").document(cid)
                                .collection("messages").document()

                            val batch = db.batch()
                            batch.set(msgRef, mapOf(
                                "senderID" to uid,
                                "text" to textMsg,
                                "sentAt" to now,
                                "read" to false
                            ))
                            batch.set(
                                db.collection("conversations").document(cid),
                                mapOf("lastMessage" to textMsg, "lastMessageAt" to now),
                                SetOptions.merge()
                            )
                            batch.commit().await()
                            draft = ""
                        } catch (e: Exception) {
                            error = "Send error: ${e.message}"
                        } finally {
                            sending = false
                        }
                    }
                },
                enabled = applicationId != null && !sending,
                colors = ButtonDefaults.buttonColors(containerColor = primary, contentColor = onPrimary)
            ) {
                Text(if (sending) "Sending..." else "Send")
            }
        }
        Text("${draft.length} / 1000", fontSize = 11.sp, color = Color.Gray)
    }
}

// =============================================================================
//  Support & Reviews
// =============================================================================
@Composable
fun SupportReviewsScreen(navController: NavController) {
    val text = MaterialTheme.colorScheme.onBackground
    val card = MaterialTheme.colorScheme.surface
    var tab by remember { mutableStateOf(0) }
    val uid = FirebaseAuth.getInstance().currentUser?.uid

    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        TabRow(selectedTabIndex = tab, containerColor = card) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Support", color = text) })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Rate Us", color = text) })
        }
        Spacer(Modifier.height(16.dp))

        if (tab == 0) SupportTab(uid) else ReviewTab(uid)
    }
}

@Composable
private fun SupportTab(uid: String?) {
    val db = FirebaseFirestore.getInstance()
    val context = LocalContext.current
    val primary = MaterialTheme.colorScheme.primary
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val card = MaterialTheme.colorScheme.surface

    val scope = rememberCoroutineScope()
    val categories = listOf("Account", "Application", "Payments")
    var category by remember { mutableStateOf(categories.first()) }
    var subject by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var submitting by remember { mutableStateOf(false) }
    var lastTicketRef by remember { mutableStateOf<String?>(null) }
    var lastReply by remember { mutableStateOf<String?>(null) }

    CustomDropdown("Category", category, categories, { category = it })
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = subject, onValueChange = { subject = it },
        label = { Text("Subject") }, modifier = Modifier.fillMaxWidth()
    )
    Spacer(Modifier.height(8.dp))
    OutlinedTextField(
        value = description, onValueChange = { description = it },
        label = { Text("Description") }, modifier = Modifier.fillMaxWidth().height(120.dp)
    )
    Spacer(Modifier.height(8.dp))
    error?.let { Text(it, color = Color.Red, fontSize = 13.sp); Spacer(Modifier.height(8.dp)) }

    Button(
        onClick = {
            if (subject.isBlank() || description.isBlank()) { error = "Please fill all fields"; return@Button }
            if (submitting) return@Button
            if (uid == null) { error = "Not logged in"; return@Button }
            submitting = true; error = null
            scope.launch {
                try {
                    val token = FirebaseAuth.getInstance().currentUser
                        ?.getIdToken(false)?.await()?.token
                        ?: run {
                            error = "Not logged in"; submitting = false; return@launch
                        }

                    // 1. Ask the API for the category reply
                    val replyRes = RetrofitClient.api.getSupportResponse(
                        auth = "Bearer $token",
                        category = category.lowercase()
                    )

                    // 2. Store the ticket with the API reply
                    val ref = db.collection("supportTickets").document()
                    ref.set(mapOf(
                        "userId" to uid,
                        "category" to category,
                        "subject" to subject,
                        "description" to description,
                        "status" to "Open",
                        "reply" to replyRes.reply,
                        "createdAt" to System.currentTimeMillis()
                    )).await()

                  lastTicketRef = ref.id.take(8).uppercase()
                    lastReply = replyRes.reply
                    subject = ""; description = ""
                    Toast.makeText(context, "Ticket submitted", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    error = "Ticket error: ${e.message}"
                } finally {
                    submitting = false
                }
            }
        },
        enabled = !submitting,
        modifier = Modifier.fillMaxWidth().height(48.dp),
        colors = ButtonDefaults.buttonColors(containerColor = primary, contentColor = onPrimary)
    ) { Text("Submit Ticket") }

    lastTicketRef?.let { ref ->
        Spacer(Modifier.height(16.dp))
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = card)
        ) {
            Column(Modifier.padding(16.dp)) {
                Text("Ticket #$ref · Open", fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Text(lastReply ?: "", fontSize = 14.sp)
            }
        }
    }
}

@Composable
private fun ReviewTab(uid: String?) {
    val db = FirebaseFirestore.getInstance()
    val primary = MaterialTheme.colorScheme.primary
    val onPrimary = MaterialTheme.colorScheme.onPrimary

    val scope = rememberCoroutineScope()
    var rating by remember { mutableStateOf(0) }
    var review by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var submitting by remember { mutableStateOf(false) }
    var thankYou by remember { mutableStateOf(false) }

    LaunchedEffect(uid) {
        if (uid == null) return@LaunchedEffect
        db.collection("reviews").document(uid).get()
            .addOnSuccessListener { doc ->
                if (doc.exists()) {
                    rating = doc.getLong("rating")?.toInt() ?: 0
                    review = doc.getString("review") ?: ""
                }
            }
    }

    Text("How was your experience?")
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        (1..5).forEach { star ->
            IconButton(onClick = { rating = star }) {
                Icon(
                    imageVector = if (star <= rating) Icons.Default.Star else Icons.Default.StarBorder,
                    contentDescription = "$star stars",
                    tint = if (star <= rating) Color(0xFFFFC107) else Color.Gray,
                    modifier = Modifier.size(32.dp)
                )
            }
        }
    }
    Text("$rating / 5", color = Color.Gray, fontSize = 12.sp)
    Spacer(Modifier.height(12.dp))

    OutlinedTextField(
        value = review,
        onValueChange = { review = it.take(500) },
        label = { Text("Review") },
        modifier = Modifier.fillMaxWidth().height(120.dp)
    )
    Text("${review.length} / 500", fontSize = 11.sp, color = Color.Gray)
    Spacer(Modifier.height(12.dp))

    error?.let { Text(it, color = Color.Red, fontSize = 13.sp); Spacer(Modifier.height(8.dp)) }
    if (thankYou) {
        Text("Thanks for your review!", color = primary, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
    }

    Button(
        onClick = {
            if (rating == 0) { error = "Please choose a star rating"; return@Button }
            if (uid == null) { error = "Not logged in"; return@Button }
            if (submitting) return@Button
            submitting = true; error = null
            scope.launch {
                try {
                    db.collection("reviews").document(uid).set(mapOf(
                        "userId" to uid,
                        "rating" to rating,
                        "review" to review,
                        "updatedAt" to System.currentTimeMillis()
                    )).await()
                    thankYou = true
                } catch (e: Exception) {
                    error = "Review error: ${e.message}"
                } finally { submitting = false }
            }
        },
        enabled = !submitting,
        modifier = Modifier.fillMaxWidth().height(48.dp),
        colors = ButtonDefaults.buttonColors(containerColor = primary, contentColor = onPrimary)
    ) { Text("Submit Review") }

    Spacer(Modifier.height(8.dp))
    Text("You can edit your review at any time", fontSize = 12.sp, color = Color.Gray)
}

// =============================================================================
//  Dropdown
// =============================================================================
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomDropdown(
    label: String,
    selectedOption: String,
    options: List<String>,
    onOptionSelected: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = !expanded }
    ) {
        OutlinedTextField(
            value = selectedOption,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
            modifier = Modifier.menuAnchor().fillMaxWidth()
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option) },
                    onClick = {
                        onOptionSelected(option)
                        expanded = false
                    }
                )
            }
        }
    }
}

// =============================================================================
//  BankLogic — unit-testable
// =============================================================================
object BankLogic {

    /**
     * Returns null if valid, otherwise the error message shown to the user.
     * Mirrors the validation in Affordability / FairPriceCheckerScreen.
     */
    fun validateProperty(
        sizeSqm: Int?,
        bedrooms: Int?,
        askingPrice: Int?
    ): String? = when {
        sizeSqm == null || sizeSqm <= 0 -> "Floor area must be a positive number"
        bedrooms == null || bedrooms < 0 -> "Bedrooms must be 0 or more"
        askingPrice == null || askingPrice <= 0 -> "Asking price must be a positive number"
        else -> null
    }

    /**
     * Fallback DTI calculation used in LoanStatusScreen when the doc has no "dti" field.
     */
    fun computeDtiFallback(income: Double, debts: Double): Double =
        if (income > 0) Math.round(debts * 12 / income * 1000) / 10.0 else 0.0

    /**
     * Status mapping used in LoanStatusScreen.
     */
    fun mapStatus(decision: String?, status: String?): String =
        if (decision.equals("Decline", true)) "Declined" else status ?: "Applied"

    /**
     * Index into STATUS_STEPS for the progress timeline.
     * Declined shows as step 1; unknown statuses fall back to 0.
     */
    fun statusIndex(status: String, steps: List<String>): Int =
        if (status == "Declined") 1
        else steps.indexOf(status).let { if (it == -1) 0 else it }

    /**
     * Message timestamp formatting used in MessagesScreen:
     * - <= 0 -> empty
     * - within 24h -> HH:mm
     * - older -> dd MMM HH:mm
     */
    fun formatMessageTime(timestamp: Long, now: Long = System.currentTimeMillis()): String {
        if (timestamp <= 0L) return ""
        val fmt = if (Math.abs(now - timestamp) < 24 * 60 * 60 * 1000L) "HH:mm" else "dd MMM HH:mm"
        return java.text.SimpleDateFormat(fmt, java.util.Locale.getDefault())
            .format(java.util.Date(timestamp))
    }

    /**
     * Check whether a broker is considered assigned to an application doc.
     */
    fun resolveBrokerId(assignedBrokerId: String?, brokerId: String?, assignedBroker: String?): String? =
        assignedBrokerId ?: brokerId ?: assignedBroker

    /**
     * Check whether a listing URL is supported.
     */
    fun isSupportedListingUrl(raw: String): Boolean {
        val url = raw.trim().lowercase()
        if (!url.startsWith("http://") && !url.startsWith("https://")) return false
        return listOf("daft.ie").any { url.contains(it) }
    }
    /**
     * Sanity check for the static dropdown lists.
     */
    fun counties(): List<String> = COUNTIES
    fun propertyTypes(): List<String> = PROPERTY_TYPES
    fun berValues(): List<String> = BER_VALUES
}