package com.example.bank

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.util.Log.e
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
import com.google.firebase.firestore.FirebaseFirestore
import com.stripe.android.PaymentConfiguration
import com.stripe.android.paymentsheet.PaymentSheet
import com.stripe.android.paymentsheet.PaymentSheetResult
import kotlinx.coroutines.delay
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
//  Session state
// =============================================================================
object SessionState {
    var currentApplicationId by mutableStateOf<String?>(null)
    var currentUserId by mutableStateOf<String?>(null)
}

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

data class ValuationResponse(
    val estimatedPrice: Double)

data class AffordabilityIn(
    val income: Int,
    val debts: Int,
    val deposit: Int,
    val propertyValue: Int,
    val termYears: Int
)

data class StressTestCreate(
    val rateShockBps: Int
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
    suspend fun affordability(@Body input: AffordabilityIn): AffordabilityResponse //I NEVER KNOW IS IT STRING OR AFFORDRESPONSE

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
    val declineReason: String? = null,
    val transactionRef: String? = null
)

// =============================================================================
//  Activity & Theme state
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
            BankTheme(darkTheme = isDarkMode) {
                MainApp()
            }
        }
    }
}

var isDarkMode by mutableStateOf(false)

// =============================================================================
//  Context Helper for Stripe
// =============================================================================
fun Context.findActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}

// =============================================================================
//  Root Navigation & Scaffold
// =============================================================================
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainApp() {
    val navController = rememberNavController()

    val backgroundColor = if (isDarkMode) Color(0xFF121212) else Color(0xFFF7F8FA)
    val textColor = if (isDarkMode) Color.White else Color.Black
    val primaryColor = if (isDarkMode) Color(0xFFFFD100) else Color(0xFF003366)
    val cardColor = if (isDarkMode) Color(0xFF1E1E1E) else Color(0xFFFFFFFF)

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route
    val isAuthScreen = currentRoute == "login" || currentRoute == "signup"
    val isDashboard = currentRoute == Screen.Dashboard.route

    MaterialTheme(
        colorScheme = if (isDarkMode) darkColorScheme() else lightColorScheme()
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = backgroundColor,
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
                                        contentDescription = "Back to Dashboard",
                                        tint = if (isDarkMode) Color.Black else Color.White
                                    )
                                }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = primaryColor,
                            titleContentColor = if (isDarkMode) Color.Black else Color.White
                        ),
                        actions = {
                            IconButton(onClick = { isDarkMode = !isDarkMode }) {
                                Icon(
                                    imageVector = if (isDarkMode) Icons.Default.LightMode else Icons.Default.DarkMode,
                                    contentDescription = "Toggle Theme",
                                    tint = if (isDarkMode) Color.Black else Color.White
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
                composable("login") { LoginScreen(navController, textColor, primaryColor) }
                composable("signup") { SignupScreen(navController, textColor, primaryColor) }
                composable(Screen.Dashboard.route) { DashboardScreen(navController, textColor, primaryColor, cardColor) }
                composable(Screen.Affordability.route) { Affordability(navController, "Affordability & Loan", textColor, primaryColor, cardColor) }
                composable(Screen.PropertyChecker.route) { FairPriceCheckerScreen(navController, textColor, primaryColor, cardColor) }
                composable(Screen.LoanStatus.route) { LoanStatusScreen(navController, textColor, primaryColor, cardColor) }
                composable(Screen.Payments.route) { PaymentsScreen(navController, textColor, primaryColor, cardColor) }
                composable(Screen.Contact.route) { PlaceholderScreen(navController, "Broker / Official Contact", textColor, primaryColor) }
                composable(Screen.Support.route) { PlaceholderScreen(navController, "Support & Reviews", textColor, primaryColor) }
            }
        }
    }
}

// =============================================================================
//  Dashboard (Grid of Buttons)
// =============================================================================
@Composable
fun DashboardScreen(
    navController: NavController,
    textColor: Color,
    primaryColor: Color,
    cardColor: Color
) {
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
        Text(
            text = "Welcome Back",
            fontSize = 28.sp,
            fontWeight = FontWeight.Bold,
            color = textColor
        )
        Text(
            text = "What would you like to do today?",
            fontSize = 16.sp,
            color = Color.Gray
        )

        Spacer(Modifier.height(16.dp))

        items.forEach { screen ->
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(80.dp)
                    .clickable { navController.navigate(screen.route) },
                colors = CardDefaults.cardColors(containerColor = cardColor),
                elevation = CardDefaults.cardElevation(4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxSize().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = screen.icon,
                        contentDescription = screen.label,
                        tint = primaryColor,
                        modifier = Modifier.size(32.dp)
                    )
                    Spacer(Modifier.width(16.dp))
                    Text(
                        text = screen.label,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = textColor
                    )
                }
            }
        }
    }
}

// =============================================================================
//  Login
// =============================================================================
@Composable
fun LoginScreen(
    navController: NavController,
    textColor: Color,
    primaryColor: Color
) {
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
            tint = primaryColor,
            modifier = Modifier.size(64.dp)
        )
        Spacer(Modifier.height(16.dp))
        Text("AL Agentic Lender", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = textColor)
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
                val auth = FirebaseAuth.getInstance()
                auth.signInWithEmailAndPassword(email.trim(), password)
                    .addOnSuccessListener { result ->
                        isLoading = false
                        SessionState.currentUserId = result.user?.uid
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
            colors = ButtonDefaults.buttonColors(containerColor = primaryColor),
            modifier = Modifier.fillMaxWidth().height(50.dp),
            enabled = !isLoading
        ) {
            Text(if (isLoading) "Logging in..." else "Login", color = textColor)
        }

        Spacer(Modifier.height(16.dp))

        OutlinedButton(
            onClick = { navController.navigate("signup") },
            modifier = Modifier.fillMaxWidth().height(50.dp)
        ) {
            Text("Sign up", color = primaryColor)
        }
    }
}

// =============================================================================
//  Sign Up
// =============================================================================
@Composable
fun SignupScreen(
    navController: NavController,
    textColor: Color,
    primaryColor: Color
) {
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
            tint = primaryColor,
            modifier = Modifier.size(64.dp)
        )
        Spacer(Modifier.height(16.dp))
        Text("Create Account", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = textColor)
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
                                    SessionState.currentUserId = uid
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
            colors = ButtonDefaults.buttonColors(containerColor = primaryColor),
            modifier = Modifier.fillMaxWidth().height(50.dp),
            enabled = !isLoading
        ) {
            Text(if (isLoading) "Creating account..." else "Sign Up", color = textColor)
        }
        Spacer(Modifier.height(16.dp))
        TextButton(onClick = { navController.popBackStack() }) {
            Text("Already have an account? Log in", color = primaryColor)
        }
    }
}

// =============================================================================
//  Affordability
// =============================================================================
@Composable
fun Affordability(
    navController: NavController,
    title: String,
    textColor: Color,
    primaryColor: Color,
    cardColor: Color
) {
    var income by remember { mutableStateOf("") }
    var monthlyDebt by remember { mutableStateOf("") }
    var deposit by remember { mutableStateOf("") }
    var propertyValue by remember { mutableStateOf("") }
    var term by remember { mutableStateOf("30") }
    var isFirstTimeBuyer by remember { mutableStateOf(true) }
    var numAdults by remember { mutableStateOf("1") }
    var numChildren by remember { mutableStateOf("0") }

    // property details, same dropdowns as the fair price checker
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

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())
    ) {
        Spacer(Modifier.height(16.dp))
        Text(title, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = textColor)
        Spacer(Modifier.height(16.dp))

        // --- HOUSEHOLD DETAILS ---
        Text("Household Details", fontWeight = FontWeight.Bold, color = primaryColor)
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
            Text("First-Time Buyer", color = textColor)
        }

        Spacer(Modifier.height(16.dp))

        // --- FINANCIALS ---
        Text("Financials", fontWeight = FontWeight.Bold, color = primaryColor)
        Spacer(Modifier.height(8.dp))

        OutlinedTextField(
            value = income, onValueChange = { income = it },
            // the backend treats this as gross yearly income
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

        // --- PROPERTY DETAILS ---
        // only needed for the full application, the quick affordability check ignores them
        Text("Property Details", fontWeight = FontWeight.Bold, color = primaryColor)
        Spacer(Modifier.height(8.dp))

        CustomDropdown(
            label = "County",
            selectedOption = county,
            options = COUNTIES,
            onOptionSelected = { county = it },
            textColor = textColor
        )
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
        CustomDropdown(
            label = "Property Type",
            selectedOption = propertyType,
            options = PROPERTY_TYPES,
            onOptionSelected = { propertyType = it },
            textColor = textColor
        )
        Spacer(Modifier.height(8.dp))
        CustomDropdown(
            label = "BER Rating",
            selectedOption = ber,
            options = BER_VALUES,
            onOptionSelected = { ber = it },
            textColor = textColor
        )

        Spacer(Modifier.height(24.dp))

        errorMsg?.let {
            Text(it, color = Color.Red, fontSize = 14.sp)
            Spacer(Modifier.height(8.dp))
        }

        responseText?.let { raw ->
            val isPass = raw.contains("Pass", ignoreCase = true)
            Card(
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                colors = CardDefaults.cardColors(containerColor = cardColor),
                elevation = CardDefaults.cardElevation(4.dp)
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("Affordability Result", fontWeight = FontWeight.Bold, color = textColor)
                    Spacer(Modifier.height(8.dp))

                    // Display Pass in Green, Fail in Red
                    if (isPass) {
                        Text("Pass", color = Color(0xFF2E7D32), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    } else {
                        Text("Fail", color = Color.Red, fontSize = 20.sp, fontWeight = FontWeight.Bold)

                        // Show the reasons in black text below the Fail
                        val reasons = raw.substringAfter("\n\n").split("\n")
                        reasons.forEach { reason ->
                            if (reason.isNotBlank()) {
                                Text(reason, color = Color.Black, fontSize = 14.sp)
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
                        val affordInput = AffordabilityIn(
                            income = incomeInt,
                            debts = debtInt,
                            deposit = depositInt,
                            propertyValue = propValInt,
                            termYears = termInt
                        )
                        val res = RetrofitClient.api.affordability(affordInput)

                        if (res.decision.equals("PASS", ignoreCase = true)) {
                            responseText = "Pass"
                        } else {
                            // If FAIL or CONDITIONAL, show the reasons
                            responseText = "Decision: ${res.decision}\n\n" + res.reasons.joinToString("\n")
                        }

                    } catch (e: Exception) {
                        errorMsg = "API error: ${e.message}"
                    } finally {
                        isChecking = false
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().height(50.dp),
            colors = ButtonDefaults.buttonColors(containerColor = primaryColor),
            enabled = !isChecking
        ) {
            Text(if (isChecking) "Checking..." else "Check Affordability", color = textColor)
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
                        // the property value doubles as the asking price so the user only types it once
                        val property = PropertyPayload(
                            county = county,
                            sizeSqm = sizeVal!!,
                            bedrooms = bedVal!!,
                            type = propertyType,
                            berRating = ber,
                            askingPrice = propValInt!!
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

                        val token = FirebaseAuth.getInstance().currentUser!!.getIdToken(false).await().token
                        val res = RetrofitClient.api.createApplication("Bearer $token", form)

                        if (res.isSuccessful) {
                            Toast.makeText(context, "Application submitted", Toast.LENGTH_LONG).show()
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
            colors = ButtonDefaults.buttonColors(containerColor = primaryColor),
            enabled = !isSubmitting
        ) {
            Text(if (isSubmitting) "Submitting..." else "Submit Full Application", color = textColor)
        }
    }
}

// =============================================================================
//  Fair Price Checker
// =============================================================================
private val BER_VALUES = listOf("A1", "A2", "A3", "B1", "B2", "B3", "C1", "C2", "C3", "D1", "D2", "E1", "E2", "F", "G")
private val PROPERTY_TYPES = listOf("Semi-D", "Detached", "Terraced", "Apartment", "Bungalow", "Duplex")
private val COUNTIES = listOf("Dublin", "Cork", "Galway", "Limerick", "Waterford", "Kildare", "Meath", "Wicklow")

@Composable
fun FairPriceCheckerScreen(
    navController: NavController,
    textColor: Color,
    primaryColor: Color,
    cardColor: Color
) {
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

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())
    ) {
        Spacer(Modifier.height(16.dp))
        Text("Fair Price Checker", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = textColor)
        Spacer(Modifier.height(16.dp))

        // 1. COUNTY DROPDOWN
        CustomDropdown(
            label = "County",
            selectedOption = county,
            options = COUNTIES,
            onOptionSelected = { county = it },
            textColor = textColor
        )
        Spacer(Modifier.height(8.dp))

        // 2. FLOOR AREA (Number Keyboard)
        OutlinedTextField(
            value = sizeSqm, onValueChange = { sizeSqm = it },
            label = { Text("Floor area (m²)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))

        // 3. BEDROOMS (Number Keyboard)
        OutlinedTextField(
            value = bedrooms, onValueChange = { bedrooms = it },
            label = { Text("Bedrooms") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))

        // 4. PROPERTY TYPE DROPDOWN
        CustomDropdown(
            label = "Property Type",
            selectedOption = propertyType,
            options = PROPERTY_TYPES,
            onOptionSelected = { propertyType = it },
            textColor = textColor
        )
        Spacer(Modifier.height(8.dp))

        // 5. BER RATING DROPDOWN
        CustomDropdown(
            label = "BER Rating",
            selectedOption = ber,
            options = BER_VALUES,
            onOptionSelected = { ber = it },
            textColor = textColor
        )
        Spacer(Modifier.height(8.dp))

        // 6. ASKING PRICE (Number Keyboard)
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
                        val spec = PropertySpec(
                            county = county,
                            sizeSqm = sizeVal!!,
                            bedrooms = bedVal!!,
                            type = propertyType,
                            berRating = ber,
                            askingPrice = askVal!!
                        )
                        val response = RetrofitClient.api.valuation(spec)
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
            colors = ButtonDefaults.buttonColors(containerColor = primaryColor)
        ) {
            Text(if (isLoading) "Checking..." else "Check Price", color = textColor)
        }

        Spacer(Modifier.height(24.dp))

        estimate?.let { est ->
            val asking = askingPrice.toDoubleOrNull() ?: 0.0
            val diffPct = if (est > 0) ((asking - est) / est) * 100.0 else 0.0
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = cardColor),
                elevation = CardDefaults.cardElevation(4.dp)
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("Estimated Value", color = textColor)
                    Text(
                        "€%,.0f".format(est),
                        fontSize = 32.sp, fontWeight = FontWeight.Bold, color = primaryColor
                    )
                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Asking price", color = textColor)
                        Text("€%,.0f".format(asking), color = textColor)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Difference", color = textColor)
                        val sign = if (diffPct >= 0) "+" else ""
                        Text(
                            "$sign%.1f%% vs estimate".format(diffPct),
                            color = if (diffPct > 10) Color.Red else primaryColor,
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
fun PaymentsScreen(
    navController: NavController,
    textColor: Color,
    primaryColor: Color,
    cardColor: Color
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var pendingPayments by remember { mutableStateOf<List<com.google.firebase.firestore.DocumentSnapshot>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var payingAppId by remember { mutableStateOf<String?>(null) }  // which card is waiting on stripe

    val uid = FirebaseAuth.getInstance().currentUser?.uid

    // stripe has to set up the payment sheet when the screen is first built
    // making it inside onClick is what caused the LifecycleOwner error
    // one sheet for the whole screen, every card's button reuses it
    val paymentSheet = PaymentSheet.Builder { result ->
        payingAppId = null
        when (result) {
            is PaymentSheetResult.Completed -> {
                // the card disappears once the stripe webhook marks the payment succeeded
                Toast.makeText(context, "Payment successful", Toast.LENGTH_SHORT).show()
            }
            is PaymentSheetResult.Canceled -> {
                Toast.makeText(context, "Payment cancelled", Toast.LENGTH_SHORT).show()
            }
            is PaymentSheetResult.Failed -> {
                Toast.makeText(context, "Payment failed: ${result.error.message}", Toast.LENGTH_LONG).show()
            }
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

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())
    ) {
        Spacer(Modifier.height(16.dp))
        Text("Pending Fees", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = textColor)
        Spacer(Modifier.height(24.dp))

        errorMsg?.let {
            Text(it, color = Color.Red)
            Spacer(Modifier.height(16.dp))
        }

        if (isLoading) {
            Text("Loading payments...", color = textColor)
        } else if (pendingPayments.isEmpty()) {
            Text("No pending payments! You're all caught up.", color = textColor)
        } else {
            pendingPayments.forEach { doc ->
                val appId = doc.getString("applicationId") ?: "—"
                val amount = doc.getLong("amount")?.toInt() ?: 0
                val purpose = doc.getString("purpose") ?: "Fee"

                Card(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                    colors = CardDefaults.cardColors(containerColor = cardColor),
                    elevation = CardDefaults.cardElevation(4.dp)
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Application", color = textColor)
                            Text("#$appId", color = textColor)
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(purpose.replace("_", " "), color = textColor)
                            Text("€%.2f".format(amount / 100.0), fontWeight = FontWeight.Bold, color = primaryColor)
                        }

                        Spacer(Modifier.height(16.dp))

                        Button(
                            onClick = {
                                payingAppId = appId
                                scope.launch {
                                    try {
                                        val token = FirebaseAuth.getInstance().currentUser?.getIdToken(false)?.await()?.token
                                            ?: return@launch

                                        // 1. the backend makes the stripe payment intent
                                        val response = RetrofitClient.api.createPaymentIntent(
                                            "Bearer $token",
                                            CreatePaymentIntentRequest(appId, purpose)
                                        )

                                        // 2. show the sheet that was made when the screen was built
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
                            enabled = payingAppId == null,  // stops a double tap making two intents
                            modifier = Modifier.fillMaxWidth().height(40.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = primaryColor)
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
fun LoanStatusScreen(
    navController: NavController,
    textColor: Color,
    primaryColor: Color,
    cardColor: Color
) {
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
                    declineReason = doc.getString("declineReason") ?: doc.getString("creditMemo"),
                    transactionRef = doc.getString("transactionRef")
                )
            }
        onDispose { registration.remove() }
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())
    ) {
        Spacer(Modifier.height(16.dp))
        Text("My Loan", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = textColor)
        Text("Application #${applicationId ?: "—"}", fontSize = 12.sp, color = Color.Gray)

        Spacer(Modifier.height(16.dp))

        when {
            loading && loan == null -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = primaryColor)
            }

            error == "No application" -> {
                Text("You don't have an application yet.", color = textColor)
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { navController.navigate(Screen.Affordability.route) },
                    colors = ButtonDefaults.buttonColors(containerColor = primaryColor)
                ) { Text("Start Application") }
            }

            error == "No connection" && loan == null -> {
                Text("No connection. Retrying when online…", color = textColor)
            }

            loan != null -> {
                val l = loan!!

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatTile("LTV", "${l.ltv.toInt()}%", primaryColor, cardColor, textColor, Modifier.weight(1f))
                    StatTile("DTI", "${l.dti}%", primaryColor, cardColor, textColor, Modifier.weight(1f))
                }

                Spacer(Modifier.height(48.dp))
                Text("Status", fontWeight = FontWeight.Bold, color = textColor)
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
                                .background(if (done) primaryColor else textColor.copy(alpha = 0.2f))
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            step,
                            color = textColor,
                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                    if (idx < STATUS_STEPS.lastIndex) {
                        Box(
                            modifier = Modifier
                                .padding(start = 7.dp)
                                .width(2.dp)
                                .height(20.dp)
                                .background(
                                    if (idx < currentIdx) primaryColor
                                    else textColor.copy(alpha = 0.2f)
                                )
                        )
                    }
                }

                if (l.status == "Declined" && !l.declineReason.isNullOrBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text("Reason: ${l.declineReason}", color = Color.Red)
                }

                Spacer(Modifier.height(24.dp))

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = cardColor)
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Transaction reference", fontSize = 12.sp, color = Color.Gray)
                        if ((l.status == "Funded" || l.status == "Closed") && !l.transactionRef.isNullOrBlank()) {
                            Text(l.transactionRef, color = primaryColor, fontWeight = FontWeight.Bold)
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
private fun StatTile(
    label: String,
    value: String,
    primaryColor: Color,
    cardColor: Color,
    textColor: Color,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = cardColor),
        elevation = CardDefaults.cardElevation(2.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(label, fontSize = 12.sp, color = Color.Gray)
            Text(value, fontSize = 28.sp, fontWeight = FontWeight.Bold, color = primaryColor)
        }
    }
}

// =============================================================================
//  Placeholder
// =============================================================================
@Composable
fun PlaceholderScreen(
    navController: NavController,
    title: String,
    textColor: Color,
    primaryColor: Color
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(title, fontSize = 22.sp, color = textColor)
        Spacer(Modifier.height(16.dp))
    }
}

// Drop down
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CustomDropdown(
    label: String,
    selectedOption: String,
    options: List<String>,
    onOptionSelected: (String) -> Unit,
    textColor: Color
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