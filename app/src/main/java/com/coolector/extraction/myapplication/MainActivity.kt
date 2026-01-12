package com.coolector.extraction.myapplication

import android.Manifest
import android.bluetooth.le.ScanResult
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresPermission
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.coolector.extraction.myapplication.ui.theme.MyApplicationTheme
import com.ecombell.extraction.sdk.BuildConfig
import com.ecombell.extraction.sdk.ECombellSDK
import com.ecombell.extraction.sdk.configs.MetaDataConfig
import com.ecombell.extraction.sdk.constants.ModbusConstants
import com.ecombell.extraction.sdk.extraction.ExtractionManager
import com.ecombell.extraction.sdk.listeners.ExtractionListener
import com.ecombell.extraction.sdk.listeners.FirmwareListener
import com.ecombell.extraction.sdk.listeners.ParsedDataListener
import com.ecombell.extraction.sdk.listeners.ScanListener
import com.ecombell.extraction.sdk.logging.LogConfig
import com.ecombell.extraction.sdk.logging.LogHelper
import com.ecombell.extraction.sdk.models.HistoryBaseInfo
import com.ecombell.extraction.sdk.models.HistoryRow
import com.ecombell.extraction.sdk.models.ModbusVariable
import com.ecombell.extraction.sdk.models.VariableUpdate
import com.ecombell.extraction.sdk.models.VariableValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val TAG = "MainActivity"

/**
 * Main screen - Uses ExtractionManager to implement the full data extraction flow
 *
 * Features:
 * 1. Bluetooth device scanning and connection
 * 2. Device data read/write
 * 3. History data extraction
 * 4. Firmware version query
 */
class MainActivity : ComponentActivity(), FirmwareListener {

    private lateinit var extractionManager: ExtractionManager

    // ==================== Listener References ====================
    private lateinit var extractionListener: ExtractionListener
    private lateinit var scanListener: ScanListener

    // UI state (managed via Compose State)
    private val _isConnected = mutableStateOf(false)
    private val _connectedDeviceMac = mutableStateOf("")
    private val _statusMessage = mutableStateOf("Ready")
    private val _scannedDevices = mutableStateOf<List<ScanResult>>(emptyList())
    private val _isScanning = mutableStateOf(false)
    private val _isExtracting = mutableStateOf(false)
    private val _extractionProgress = mutableStateOf(0f)
    private val _firmwareVersion = mutableStateOf("")
    private val _receivedData = mutableStateOf<List<String>>(emptyList())

    // ==================== Bluetooth Authentication State ====================
    private val _isAuthenticated = mutableStateOf(false)
    private val _authenticationStatus = mutableStateOf("")
    private val _showAuthDialog = mutableStateOf(false)

    // ==================== Parameter Read/Write State ====================
    private val _queryResult = mutableStateOf("")
    private val _saveResult = mutableStateOf("")
    private val _showParameterDialog = mutableStateOf(false)

    // ==================== History Extraction State ====================
    private val _historyExtracting = mutableStateOf(false)
    private val _historyProgress = mutableStateOf(0f)
    // Updated UI-layer data structure
    private val _historyRecords = mutableStateOf<List<HistoryRow>>(emptyList())
    private val _historyBaseInfo = mutableStateOf<HistoryBaseInfo?>(null)
    private val _showHistoryDialog = mutableStateOf(false)

    // ==================== NormalInfo Configuration State ====================
    private val _normalInfoData = mutableStateOf<List<VariableValue>>(emptyList())
    private val _normalInfoLoading = mutableStateOf(false)
    private val _showNormalInfoDialog = mutableStateOf(false)
    private val _normalInfoEditValues = mutableStateOf<Map<String, String>>(emptyMap())

    // ==================== Board Test State ====================
    private val _boardTestRunning = mutableStateOf(false)
    private val _boardTestResult =
            mutableStateOf<com.ecombell.extraction.sdk.models.BoardTestResult?>(null)
    private val _showBoardTestDialog = mutableStateOf(false)

    // Default password (configurable)
    private val defaultPassword = "123455"

    // Scanned device map (MAC -> ScanResult)
    private val scannedMap = mutableMapOf<String, ScanResult>()

    // Permission request
    private val permissionLauncher =
            registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
                    permissions ->
                val allGranted = permissions.values.all { it }
                if (allGranted) {
                    Toast.makeText(this, "Permissions granted", Toast.LENGTH_LONG).show()
                } else {
                    val deniedList =
                            permissions.filter { !it.value }.keys.joinToString("\n") {
                                it.substringAfterLast(".")
                            }
                    Toast.makeText(
                                    this,
                                    "The following permissions are required:\n$deniedList",
                                    Toast.LENGTH_LONG
                            )
                            .show()
                }
            }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Initialize SDK
        val logConfig =
                if (BuildConfig.DEBUG) {
                    LogConfig.debug()
                } else {
                    LogConfig.minimal()
                }
        ECombellSDK.initialize(this, logConfig)
        extractionManager = ExtractionManager(this)

        // Register listeners
        setupExtractionListeners()
        setupScanListeners()

        // Request permissions
        requestBluetoothPermissions()

        enableEdgeToEdge()
        setContent {
            MyApplicationTheme {
                MainScreen(
                        isConnected = _isConnected.value,
                        isAuthenticated = _isAuthenticated.value,
                        authenticationStatus = _authenticationStatus.value,
                        showAuthDialog = _showAuthDialog.value,
                        connectedDeviceMac = _connectedDeviceMac.value,
                        statusMessage = _statusMessage.value,
                        scannedDevices = _scannedDevices.value,
                        isScanning = _isScanning.value,
                        isExtracting = _isExtracting.value,
                        extractionProgress = _extractionProgress.value,
                        firmwareVersion = _firmwareVersion.value,
                        receivedData = _receivedData.value,
                        onStartScan = {
                            if (checkBluetoothPermission(Manifest.permission.BLUETOOTH_SCAN)) {
                                startScan()
                            } else {
                                Toast.makeText(
                                                this,
                                                "Missing Bluetooth scan permission",
                                                Toast.LENGTH_SHORT
                                        )
                                        .show()
                            }
                        },
                        onStopScan = {
                            if (checkBluetoothPermission(Manifest.permission.BLUETOOTH_SCAN)) {
                                stopScan()
                            } else {
                                Toast.makeText(
                                                this,
                                                "Missing Bluetooth scan permission",
                                                Toast.LENGTH_SHORT
                                        )
                                        .show()
                            }
                        },
                        onConnect = { deviceMac -> connectDevice(deviceMac) },
                        onDisconnect = { disconnectDevice() },
                        onAuthenticate = { password ->
                            if (checkBluetoothPermission(Manifest.permission.BLUETOOTH_CONNECT)) {
                                authenticateBluetooth(password)
                            }
                        },
                        onDismissAuthDialog = { _showAuthDialog.value = false },
                        onReadFirmwareVersion = { readFirmwareVersion() },
                        onReadBatchVariables = {
                            if (checkBluetoothPermission(Manifest.permission.BLUETOOTH_CONNECT)) {
                                readNormalInfoConfiguration()
                            } else {
                                Toast.makeText(
                                                this,
                                                "Missing Bluetooth connect permission",
                                                Toast.LENGTH_SHORT
                                        )
                                        .show()
                            }
                        },
                        onShowParameterDialog = { _showParameterDialog.value = true },
                        queryResult = _queryResult.value,
                        saveResult = _saveResult.value,
                        showParameterDialog = _showParameterDialog.value,
                        onDismissParameterDialog = { _showParameterDialog.value = false },
                        onQueryParameter = { slaveAddr, regAddr, regType, dataFormat ->
                            queryParameter(slaveAddr, regAddr, regType, dataFormat)
                        },
                        onSaveParameter = { slaveAddr, regAddr, regType, dataFormat, value ->
                            saveParameter(slaveAddr, regAddr, regType, dataFormat, value)
                        },
                        historyExtracting = _historyExtracting.value,
                        historyProgress = _historyProgress.value,
                        historyRecords = _historyRecords.value,
                        historyBaseInfo = _historyBaseInfo.value,
                        showHistoryDialog = _showHistoryDialog.value,
                        onShowHistoryDialog = { _showHistoryDialog.value = true },
                        onDismissHistoryDialog = { _showHistoryDialog.value = false },
                        onStartHistoryExtraction = { begin, end ->
                            startHistoryExtraction(begin, end)
                        },
                        onReadHistoryBaseInfo = { begin, end -> readHistoryBaseInfo(begin, end) },
                        normalInfoData = _normalInfoData.value,
                        normalInfoLoading = _normalInfoLoading.value,
                        showNormalInfoDialog = _showNormalInfoDialog.value,
                        normalInfoEditValues = _normalInfoEditValues.value,
                        onShowNormalInfoDialog = { _showNormalInfoDialog.value = true },
                        onDismissNormalInfoDialog = { _showNormalInfoDialog.value = false },
                        onReadNormalInfo = { readNormalInfoForEdit() },
                        onSaveNormalInfo = { saveNormalInfoBatch() },
                        onUpdateNormalInfoValue = { key, value ->
                            _normalInfoEditValues.value =
                                    _normalInfoEditValues.value + (key to value)
                        },
                        // Pass board-test params
                        boardTestRunning = _boardTestRunning.value,
                        boardTestResult = _boardTestResult.value,
                        showBoardTestDialog = _showBoardTestDialog.value,
                        onPerformBoardTest = {
                            if (checkBluetoothPermission(Manifest.permission.BLUETOOTH_CONNECT)) {
                                performBoardTest()
                            } else {
                                Toast.makeText(
                                                this,
                                                "Missing Bluetooth connect permission",
                                                Toast.LENGTH_SHORT
                                        )
                                        .show()
                            }
                        },
                        onDismissBoardTestDialog = { _showBoardTestDialog.value = false }
                )
            }
        }
    }

    private fun setupExtractionListeners() {
        extractionListener =
                object : ExtractionListener {
                    override fun onExtractionStarted() {
                        runOnUiThread {
                            _isExtracting.value = true
                            _extractionProgress.value = 0f
                            _statusMessage.value = "Extracting data..."
                        }
                    }

                    override fun onExtractionProgress(dataType: String, progress: Float) {
                        runOnUiThread {
                            _extractionProgress.value = progress
                            _statusMessage.value =
                                    "Extracting: $dataType - ${(progress * 100).toInt()}%"
                        }
                    }

                    override fun onExtractionCompleted(
                            success: Boolean,
                            summary: Map<String, Any>
                    ) {
                        runOnUiThread {
                            _isExtracting.value = false
                            if (success) {
                                val totalRecords = summary["totalRecords"] as? Int ?: 0
                                _statusMessage.value =
                                        "Extraction completed! Total: $totalRecords records"
                                Toast.makeText(
                                                this@MainActivity,
                                                "Extraction completed! Total: $totalRecords records",
                                                Toast.LENGTH_SHORT
                                        )
                                        .show()
                            } else {
                                _statusMessage.value = "Extraction failed"
                                Toast.makeText(
                                                this@MainActivity,
                                                "Extraction failed",
                                                Toast.LENGTH_SHORT
                                        )
                                        .show()
                            }
                        }
                    }

                    override fun onDataReceived(dataType: String, payload: ByteArray) {
                        runOnUiThread {
                            val dataHex = payload.joinToString(" ") { "%02X".format(it) }
                            val message = "[$dataType] $dataHex"
                            _receivedData.value = (_receivedData.value + message).takeLast(20)
                        }
                    }

                    override fun onError(errorCode: Int, message: String) {
                        runOnUiThread {
                            _statusMessage.value = "Error ($errorCode): $message"
                            Toast.makeText(this@MainActivity, "Error: $message", Toast.LENGTH_LONG)
                                    .show()
                        }
                    }

                    override fun onDeviceConnected(mac: String) {
                        runOnUiThread {
                            _isConnected.value = true
                            _connectedDeviceMac.value = mac
                            _statusMessage.value = "Device connected: $mac"
                            Toast.makeText(
                                            this@MainActivity,
                                            "Device connected",
                                            Toast.LENGTH_SHORT
                                    )
                                    .show()

                            // Auto-authenticate
                            if (ActivityCompat.checkSelfPermission(
                                            this@MainActivity,
                                            Manifest.permission.BLUETOOTH_CONNECT
                                    ) == PackageManager.PERMISSION_GRANTED
                            ) {
                                autoAuthenticate()
                            }
                        }
                    }

                    override fun onDeviceDisconnected(mac: String) {
                        runOnUiThread {
                            _isConnected.value = false
                            _isAuthenticated.value = false // Clear auth state on disconnect
                            _connectedDeviceMac.value = ""
                            _statusMessage.value = "Device disconnected"
                            _firmwareVersion.value = ""
                            _authenticationStatus.value = ""
                            Toast.makeText(
                                            this@MainActivity,
                                            "Device disconnected",
                                            Toast.LENGTH_SHORT
                                    )
                                    .show()
                        }
                    }
                }

        extractionManager.addExtractionListener(extractionListener)
        extractionManager.addFirmwareListener(this)

        // Add structured data listener
        val parsedDataListener =
                object : ParsedDataListener {
                    override fun onVariableReceived(variable: VariableValue) {
                        runOnUiThread {
                            val message =
                                    "[Variable] ${variable.name}: ${variable.formattedValue()}"
                            _receivedData.value = (_receivedData.value + message).takeLast(20)
                            LogHelper.d(
                                    TAG,
                                    "Received variable: ${variable.name} = ${variable.value}"
                            )
                        }
                    }

                    override fun onVariableGroupReceived(
                            groupName: String,
                            variables: List<VariableValue>
                    ) {
                        runOnUiThread {
                            val message = "[Variable Group] $groupName: ${variables.size} variables"
                            _receivedData.value = (_receivedData.value + message).takeLast(20)
                            LogHelper.d(
                                    TAG,
                                    "Received variable group: $groupName, ${variables.size} variables"
                            )
                        }
                    }

                    override fun onHistoryRowReceived(row: HistoryRow) {
                        runOnUiThread {
                            val message = "[History] Row ${row.rowNumber}, ${row.dateTime}"
                            _receivedData.value = (_receivedData.value + message).takeLast(20)
                            LogHelper.d(TAG, "Received history row: ${row.rowNumber}")
                        }
                    }
                }

        extractionManager.addParsedDataListener(parsedDataListener)
    }

    private fun setupScanListeners() {
        scanListener =
                object : ScanListener {
                    override fun onScanStarted() {
                        _isScanning.value = true
                        _statusMessage.value = "Scanning for devices..."
                    }

                    // override fun onDeviceFound(result: ScanResult) {
                    //     _scannedDevices.value = bluetoothManager.getScannedDevices()
                    //     _statusMessage.value = "Found ${_scannedDevices.value.size} devices"
                    // }

                    override fun onDeviceFound(result: ScanResult) {
                        val mac = result.device.address
                        scannedMap[mac] =
                                result // If found again, update it (RSSI/advertising data may
                        // change)
                        _scannedDevices.value = scannedMap.values.toList()
                    }

                    override fun onScanStopped(devices: List<ScanResult>) {
                        _isScanning.value = false
                        _statusMessage.value = "Scan completed, total ${devices.size} devices"
                    }

                    override fun onScanFailed() {
                        _isScanning.value = false
                        _statusMessage.value = "Scan failed"
                    }
                }

        extractionManager.addScanListener(scanListener)
    }

    // ==================== Permissions ====================

    private fun checkBluetoothPermission(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(this, permission) ==
                PackageManager.PERMISSION_GRANTED
    }

    private fun requestBluetoothPermissions() {
        val permissions =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    arrayOf(
                            Manifest.permission.BLUETOOTH_SCAN,
                            Manifest.permission.BLUETOOTH_CONNECT
                    )
                } else {
                    arrayOf(
                            Manifest.permission.BLUETOOTH,
                            Manifest.permission.BLUETOOTH_ADMIN,
                            Manifest.permission.ACCESS_FINE_LOCATION
                    )
                }

        val needRequest =
                permissions.any {
                    ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
                }

        if (needRequest) {
            permissionLauncher.launch(permissions)
        }
    }

    // ==================== Bluetooth Operations ====================

    @RequiresPermission(Manifest.permission.BLUETOOTH_SCAN)
    private fun startScan() {
        _scannedDevices.value = emptyList()
        scannedMap.clear()
        extractionManager.startScan()
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_SCAN)
    private fun stopScan() {
        extractionManager.stopScan()
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun connectDevice(deviceMac: String) {
        lifecycleScope.launch {
            val result = extractionManager.connect(deviceMac)
            result.onFailure { error ->
                _statusMessage.value = "Connection failed: ${error.message}"
                Toast.makeText(
                                this@MainActivity,
                                "Connection failed: ${error.message}",
                                Toast.LENGTH_LONG
                        )
                        .show()
            }
        }
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun disconnectDevice() {
        extractionManager.disconnect()
    }

    // ==================== History Data Extraction ====================

    /** Start extracting history data - uses the new API */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun startHistoryExtraction(beginTimestamp: Int, endTimestamp: Int) {
        if (!_isConnected.value) {
            Toast.makeText(this, "Please connect to the device first", Toast.LENGTH_SHORT).show()
            return
        }

        if (!_isAuthenticated.value) {
            Toast.makeText(
                            this,
                            "Device not authenticated. Please complete authentication first",
                            Toast.LENGTH_LONG
                    )
                    .show()
            _showAuthDialog.value = true
            return
        }

        lifecycleScope.launch {
            _historyExtracting.value = true
            _historyProgress.value = 0f
            _historyRecords.value = emptyList()
            _statusMessage.value = "Extracting history data..."

            val result =
                    extractionManager.extractHistoryData(
                            slaveAddr = 1,
                            beginTimestamp = beginTimestamp,
                            endTimestamp = endTimestamp,
                            onProgress = { current: Int, total: Int ->
                                runOnUiThread {
                                    _historyProgress.value = current.toFloat() / total
                                    _statusMessage.value =
                                            "Extracting: $current/$total (${(current.toFloat() / total * 100).toInt()}%)"
                                }
                            },
                            onRowReceived = { historyRow: HistoryRow ->
                                runOnUiThread {
                                    _historyRecords.value = _historyRecords.value + historyRow
                                    LogHelper.d(
                                            TAG,
                                            "Received history row: ${historyRow.rowNumber}, ${historyRow.dateTime}"
                                    )
                                }
                            }
                    )

            result
                    .onSuccess { extractionResult ->
                        runOnUiThread {
                            _historyExtracting.value = false
                            val totalRows = extractionResult.rows.size
                            _statusMessage.value =
                                    "History extraction completed! Total: $totalRows records"
                            Toast.makeText(
                                            this@MainActivity,
                                            "Extraction completed! Total: $totalRows records",
                                            Toast.LENGTH_LONG
                                    )
                                    .show()
                        }
                    }
                    .onFailure { error ->
                        runOnUiThread {
                            _historyExtracting.value = false
                            _statusMessage.value = "History extraction failed: ${error.message}"
                            Toast.makeText(
                                            this@MainActivity,
                                            "Extraction failed: ${error.message}",
                                            Toast.LENGTH_LONG
                                    )
                                    .show()
                        }
                    }
        }
    }

    /** Read history base info - uses the new API */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun readHistoryBaseInfo(beginTimestamp: Int, endTimestamp: Int) {
        if (!_isConnected.value) {
            Toast.makeText(this, "Please connect to the device first", Toast.LENGTH_SHORT).show()
            return
        }

        if (!_isAuthenticated.value) {
            Toast.makeText(
                            this,
                            "Device not authenticated. Please complete authentication first",
                            Toast.LENGTH_LONG
                    )
                    .show()
            _showAuthDialog.value = true
            return
        }

        lifecycleScope.launch {
            _statusMessage.value = "Reading history info..."

            val result =
                    extractionManager.readHistoryBaseInfo(
                            slaveAddr = 1,
                            beginTimestamp = beginTimestamp,
                            endTimestamp = endTimestamp
                    )

            result
                    .onSuccess { historyBaseInfo ->
                        runOnUiThread {
                            _historyBaseInfo.value = historyBaseInfo

                            _statusMessage.value =
                                    "Total history records: ${historyBaseInfo.rowCount}"
                            Toast.makeText(
                                            this@MainActivity,
                                            "Total history records: ${historyBaseInfo.rowCount}",
                                            Toast.LENGTH_SHORT
                                    )
                                    .show()
                        }
                    }
                    .onFailure { error ->
                        runOnUiThread {
                            _statusMessage.value = "Read failed: ${error.message}"
                            Toast.makeText(
                                            this@MainActivity,
                                            "Read failed: ${error.message}",
                                            Toast.LENGTH_LONG
                                    )
                                    .show()
                        }
                    }
        }
    }

    // ==================== Bluetooth Authentication ====================
    /** Bluetooth password authentication */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun authenticateBluetooth(password: String) {
        if (!_isConnected.value) {
            Toast.makeText(this, "Please connect to the device first", Toast.LENGTH_SHORT).show()
            return
        }

        lifecycleScope.launch {
            _authenticationStatus.value = "Authenticating..."

            val result = extractionManager.authenticateBluetooth(password)

            result
                    .onSuccess { success ->
                        runOnUiThread {
                            _isAuthenticated.value = success
                            _showAuthDialog.value = false

                            if (success) {
                                _authenticationStatus.value = "Authentication succeeded ✓"
                                Toast.makeText(
                                                this@MainActivity,
                                                "Authentication succeeded",
                                                Toast.LENGTH_SHORT
                                        )
                                        .show()

                                // TODO: auto-read device info after auth succeeds
                                // readFirmwareVersion()
                            } else {
                                _authenticationStatus.value = "Authentication failed ✗"
                                Toast.makeText(
                                                this@MainActivity,
                                                "Incorrect password. Please try again",
                                                Toast.LENGTH_LONG
                                        )
                                        .show()
                                _showAuthDialog.value = true
                            }
                        }
                    }
                    .onFailure { error ->
                        runOnUiThread {
                            _isAuthenticated.value = false
                            _authenticationStatus.value = "Authentication error"
                            Toast.makeText(
                                            this@MainActivity,
                                            "Authentication failed: ${error.message}",
                                            Toast.LENGTH_LONG
                                    )
                                    .show()
                        }
                    }
        }
    }

    /** Auto-authenticate (runs after connecting) */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun autoAuthenticate() {
        lifecycleScope.launch {
            delay(2000) // Wait for the connection to stabilize
            authenticateBluetooth(defaultPassword)
        }
    }

    // ==================== Firmware Operations ====================
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun readFirmwareVersion() {
        if (!_isConnected.value) {
            Toast.makeText(this, "Please connect to the device first", Toast.LENGTH_SHORT).show()
            return
        }

        lifecycleScope.launch {
            val result = extractionManager.readFirmwareVersion()
            result.onFailure { error ->
                Toast.makeText(
                                this@MainActivity,
                                "Failed to read firmware version: ${error.message}",
                                Toast.LENGTH_LONG
                        )
                        .show()
            }
        }
    }

    // ==================== Device Data Read/Write ====================

    /** Parameter query - uses the new API */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun queryParameter(slaveAddr: Int, regAddr: Int, regType: String, dataFormat: String) {
        if (!_isConnected.value) {
            Toast.makeText(this, "Please connect to the device first", Toast.LENGTH_SHORT).show()
            return
        }

        if (!_isAuthenticated.value) {
            Toast.makeText(
                            this,
                            "Device not authenticated. Please complete authentication first",
                            Toast.LENGTH_LONG
                    )
                    .show()
            _showAuthDialog.value = true
            return
        }

        lifecycleScope.launch {
            _queryResult.value = "Querying..."
            _statusMessage.value = "Querying parameter..."

            // Create ModbusVariable for readVariable
            val variable =
                    ModbusVariable(regType = regType, address = regAddr, dataFormat = dataFormat)

            val result =
                    extractionManager.readVariable(
                            variable = variable,
                            slaveAddr = slaveAddr,
                            includeRaw = false
                    )

            result
                    .onSuccess { variableValue ->
                        runOnUiThread {
                            // Use structured VariableValue
                            val displayValue = variableValue.formattedValue()
                            println("Query result: $displayValue")
                            _queryResult.value =
                                    "Query succeeded\nName: ${variableValue.name}\nAddress: 0x${regAddr.toString(16).uppercase()}\nValue: $displayValue"
                            _statusMessage.value = "Query completed"
                            Toast.makeText(
                                            this@MainActivity,
                                            "Query succeeded: $displayValue",
                                            Toast.LENGTH_SHORT
                                    )
                                    .show()
                        }
                    }
                    .onFailure { error ->
                        runOnUiThread {
                            _queryResult.value = "Query failed\n${error.message}"
                            _statusMessage.value = "Query failed"
                            Toast.makeText(
                                            this@MainActivity,
                                            "Query failed: ${error.message}",
                                            Toast.LENGTH_LONG
                                    )
                                    .show()
                        }
                    }
        }
    }

    /** Parameter save - uses the new API */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun saveParameter(
            slaveAddr: Int,
            regAddr: Int,
            regType: String,
            dataFormat: String,
            value: String
    ) {
        if (!_isConnected.value) {
            Toast.makeText(this, "Please connect to the device first", Toast.LENGTH_SHORT).show()
            return
        }

        if (!_isAuthenticated.value) {
            Toast.makeText(
                            this,
                            "Device not authenticated. Please complete authentication first",
                            Toast.LENGTH_LONG
                    )
                    .show()
            _showAuthDialog.value = true
            return
        }

        lifecycleScope.launch {
            _saveResult.value = "Saving..."
            _statusMessage.value = "Saving parameter..."

            // Create ModbusVariable for the new API
            val variable =
                    ModbusVariable(regType = regType, address = regAddr, dataFormat = dataFormat)

            // Pass the string directly; the SDK parses & validates based on the data format
            val result =
                    extractionManager.writeVariable(
                            variable = variable,
                            value = value,
                            slaveAddr = slaveAddr
                    )

            result
                    .onSuccess {
                        runOnUiThread {
                            _saveResult.value =
                                    "Save succeeded\nAddress: 0x${regAddr.toString(16).uppercase()}\nValue: $value"
                            _statusMessage.value = "Save completed"
                            Toast.makeText(this@MainActivity, "Parameter saved", Toast.LENGTH_SHORT)
                                    .show()
                        }
                    }
                    .onFailure { error ->
                        runOnUiThread {
                            _saveResult.value = "Save failed\n${error.message}"
                            _statusMessage.value = "Save failed"
                            Toast.makeText(
                                            this@MainActivity,
                                            "Save failed: ${error.message}",
                                            Toast.LENGTH_LONG
                                    )
                                    .show()
                        }
                    }
        }
    }

    // ==================== Batch Request Examples ====================

    /** Read NormalInfo config group - uses the new API */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun readNormalInfoConfiguration(slaveAddr: Int = 1) {
        if (!_isConnected.value) {
            Toast.makeText(this, "Please connect to the device first", Toast.LENGTH_SHORT).show()
            return
        }

        if (!_isAuthenticated.value) {
            Toast.makeText(
                            this,
                            "Device not authenticated. Please complete authentication first",
                            Toast.LENGTH_LONG
                    )
                    .show()
            _showAuthDialog.value = true
            return
        }

        lifecycleScope.launch {
            _statusMessage.value = "Reading NormalInfo configuration..."

            val result =
                    extractionManager.readVariableGroup(
                            group = MetaDataConfig.normalInfo,
                            slaveAddr = slaveAddr,
                            includeRaw = false
                    )

            result
                    .onSuccess { groupResult ->
                        runOnUiThread {
                            // Show summary info
                            val message =
                                    "[${groupResult.groupName}] ${groupResult.values.size} variables"
                            _receivedData.value = (_receivedData.value + message).takeLast(50)

                            // Show each variable's value
                            groupResult.values.forEach { variable ->
                                val varMessage = "  ${variable.name}: ${variable.formattedValue()}"
                                _receivedData.value =
                                        (_receivedData.value + varMessage).takeLast(50)
                            }

                            _statusMessage.value =
                                    "Read completed: ${groupResult.values.size} variables"
                            Toast.makeText(this@MainActivity, "Read succeeded", Toast.LENGTH_SHORT)
                                    .show()
                        }
                    }
                    .onFailure { error ->
                        runOnUiThread {
                            _statusMessage.value = "Read failed: ${error.message}"
                            Toast.makeText(this@MainActivity, "${error.message}", Toast.LENGTH_LONG)
                                    .show()
                        }
                    }
        }
    }

    /** Read NormalInfo config group for editing - uses the new API */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun readNormalInfoForEdit(slaveAddr: Int = 1) {
        if (!_isConnected.value) {
            Toast.makeText(this, "Please connect to the device first", Toast.LENGTH_SHORT).show()
            return
        }

        if (!_isAuthenticated.value) {
            Toast.makeText(
                            this,
                            "Device not authenticated. Please complete authentication first",
                            Toast.LENGTH_LONG
                    )
                    .show()
            _showAuthDialog.value = true
            return
        }

        lifecycleScope.launch {
            _normalInfoLoading.value = true
            _statusMessage.value = "Reading NormalInfo configuration..."

            val group = MetaDataConfig.normalInfo

            val result =
                    extractionManager.readVariableGroup(
                            group = group,
                            slaveAddr = slaveAddr,
                            includeRaw = false
                    )

            result
                    .onSuccess { groupResult ->
                        runOnUiThread {
                            _normalInfoLoading.value = false

                            // Store VariableValue list directly
                            _normalInfoData.value = groupResult.values

                            // Initialize edit values (id -> formattedValue)
                            _normalInfoEditValues.value =
                                    groupResult.values.associate { it.id to it.formattedValue() }

                            _statusMessage.value = "NormalInfo configuration loaded"
                            _showNormalInfoDialog.value = true
                            Toast.makeText(
                                            this@MainActivity,
                                            "Read succeeded: ${groupResult.values.size} parameters",
                                            Toast.LENGTH_SHORT
                                    )
                                    .show()
                        }
                    }
                    .onFailure { error ->
                        runOnUiThread {
                            _normalInfoLoading.value = false
                            _statusMessage.value = "Read failed: ${error.message}"
                            Toast.makeText(
                                            this@MainActivity,
                                            "Read failed: ${error.message}",
                                            Toast.LENGTH_LONG
                                    )
                                    .show()
                        }
                    }
        }
    }

    /** Batch save NormalInfo configuration - uses the new API */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun saveNormalInfoBatch(slaveAddr: Int = 1) {
        if (!_isConnected.value || !_isAuthenticated.value) {
            Toast.makeText(
                            this,
                            "Please connect and authenticate the device first",
                            Toast.LENGTH_SHORT
                    )
                    .show()
            return
        }

        lifecycleScope.launch {
            _statusMessage.value = "Saving configuration..."

            // Build the update list (only modified values)
            val updates =
                    _normalInfoData.value.mapNotNull { variable ->
                        val newValue =
                                _normalInfoEditValues.value[variable.id] ?: return@mapNotNull null
                        val originalValue = variable.formattedValue()

                        if (newValue != originalValue) {
                            VariableUpdate(
                                    variable =
                                            ModbusVariable(
                                                    regType =
                                                            ModbusConstants.RegisterType
                                                                    .OUTPUT_REGISTER,
                                                    address = variable.address,
                                                    dataFormat = variable.dataFormat
                                            ),
                                    newValue = newValue
                            )
                        } else {
                            null
                        }
                    }

            if (updates.isEmpty()) {
                runOnUiThread {
                    _statusMessage.value = "No changes to save"
                    Toast.makeText(this@MainActivity, "No changes", Toast.LENGTH_SHORT).show()
                }
                return@launch
            }

            // Use batch write API
            val result =
                    extractionManager.writeVariableGroup(
                            updates = updates,
                            slaveAddr = slaveAddr,
                            delayBetweenWrites = 100
                    )

            result
                    .onSuccess { batchResult ->
                        runOnUiThread {
                            _statusMessage.value =
                                    "Save completed: success ${batchResult.successCount}, failed ${batchResult.failCount}"
                            Toast.makeText(
                                            this@MainActivity,
                                            "Save completed\nSuccess: ${batchResult.successCount}\nFailed: ${batchResult.failCount}",
                                            Toast.LENGTH_LONG
                                    )
                                    .show()

                            if (batchResult.allSuccess) {
                                _showNormalInfoDialog.value = false
                            }
                        }
                    }
                    .onFailure { error ->
                        runOnUiThread {
                            _statusMessage.value = "Batch save failed: ${error.message}"
                            Toast.makeText(
                                            this@MainActivity,
                                            "Save failed: ${error.message}",
                                            Toast.LENGTH_LONG
                                    )
                                    .show()
                        }
                    }
        }
    }

    // ==================== Board Test ====================

    /** Perform board test */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    private fun performBoardTest(slaveAddr: Int = 1) {
        if (!_isConnected.value) {
            Toast.makeText(this, "Please connect to the device first", Toast.LENGTH_SHORT).show()
            return
        }

        if (!_isAuthenticated.value) {
            Toast.makeText(
                            this,
                            "Device not authenticated. Please complete authentication first",
                            Toast.LENGTH_LONG
                    )
                    .show()
            _showAuthDialog.value = true
            return
        }

        lifecycleScope.launch {
            _boardTestRunning.value = true
            _statusMessage.value = "Running board test..."

            val result = extractionManager.performBoardTest(slaveAddr)

            result
                    .onSuccess { testResult ->
                        runOnUiThread {
                            _boardTestRunning.value = false
                            _boardTestResult.value = testResult
                            _showBoardTestDialog.value = true

                            val status = if (testResult.testPassed) "Passed" else "Failed"
                            _statusMessage.value = "Board test completed: $status"
                            Toast.makeText(
                                            this@MainActivity,
                                            "Board test $status\n${testResult.details}",
                                            Toast.LENGTH_LONG
                                    )
                                    .show()
                        }
                    }
                    .onFailure { error ->
                        runOnUiThread {
                            _boardTestRunning.value = false
                            _statusMessage.value = "Board test failed: ${error.message}"
                            Toast.makeText(
                                            this@MainActivity,
                                            "Board test failed: ${error.message}",
                                            Toast.LENGTH_LONG
                                    )
                                    .show()
                        }
                    }
        }
    }

    // ==================== FirmwareListener Implementation ====================

    override fun onFirmwareVersionReceived(version: String) {
        runOnUiThread {
            _firmwareVersion.value = version
            _statusMessage.value = "Firmware version: $version"
        }
    }

    override fun onFirmwareError(errorCode: Int, message: String) {
        runOnUiThread {
            _statusMessage.value = "Firmware error: $message"
            Toast.makeText(this, "Firmware error: $message", Toast.LENGTH_LONG).show()
        }
    }

    // ==================== Lifecycle Management ====================

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    override fun onDestroy() {
        super.onDestroy()

        // Remove listeners
        extractionManager.removeExtractionListener(extractionListener)
        extractionManager.removeFirmwareListener(this)
        extractionManager.removeScanListener(scanListener)

        // Release resources
        if (extractionManager.isConnected()) {
            extractionManager.disconnect()
        }
        extractionManager.release()
    }
}

// ==================== Compose UI ====================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
        isConnected: Boolean,
        isAuthenticated: Boolean,
        authenticationStatus: String,
        showAuthDialog: Boolean,
        connectedDeviceMac: String,
        statusMessage: String,
        scannedDevices: List<ScanResult>,
        isScanning: Boolean,
        isExtracting: Boolean,
        extractionProgress: Float,
        firmwareVersion: String,
        receivedData: List<String>,
        onStartScan: () -> Unit,
        onStopScan: () -> Unit,
        onConnect: (String) -> Unit,
        onDisconnect: () -> Unit,
        onAuthenticate: (String) -> Unit,
        onDismissAuthDialog: () -> Unit,
        onReadFirmwareVersion: () -> Unit,
        onReadBatchVariables: () -> Unit,
        onShowParameterDialog: () -> Unit,
        queryResult: String,
        saveResult: String,
        showParameterDialog: Boolean,
        onDismissParameterDialog: () -> Unit,
        onQueryParameter: (Int, Int, String, String) -> Unit,
        onSaveParameter: (Int, Int, String, String, String) -> Unit,
        historyExtracting: Boolean,
        historyProgress: Float,
        historyRecords: List<HistoryRow>,
        historyBaseInfo: HistoryBaseInfo?,
        showHistoryDialog: Boolean,
        onShowHistoryDialog: () -> Unit,
        onDismissHistoryDialog: () -> Unit,
        onStartHistoryExtraction: (Int, Int) -> Unit,
        onReadHistoryBaseInfo: (Int, Int) -> Unit,
        normalInfoData: List<VariableValue>,
        normalInfoLoading: Boolean,
        showNormalInfoDialog: Boolean,
        normalInfoEditValues: Map<String, String>,
        onShowNormalInfoDialog: () -> Unit,
        onDismissNormalInfoDialog: () -> Unit,
        onReadNormalInfo: () -> Unit,
        onSaveNormalInfo: () -> Unit,
        onUpdateNormalInfoValue: (String, String) -> Unit,
        boardTestRunning: Boolean,
        boardTestResult: com.ecombell.extraction.sdk.models.BoardTestResult?,
        showBoardTestDialog: Boolean,
        onPerformBoardTest: () -> Unit,
        onDismissBoardTestDialog: () -> Unit
) {

    // Authentication dialog
    if (showAuthDialog) {
        AuthenticationDialog(onAuthenticate = onAuthenticate, onDismiss = onDismissAuthDialog)
    }

    // Parameter dialog
    if (showParameterDialog) {
        ParameterDialog(
                onQuery = onQueryParameter,
                onSave = onSaveParameter,
                onDismiss = onDismissParameterDialog,
                queryResult = queryResult,
                saveResult = saveResult
        )
    }

    // History dialog
    if (showHistoryDialog) {
        HistoryExtractionDialog(
                historyExtracting = historyExtracting,
                historyProgress = historyProgress,
                historyRecords = historyRecords,
                historyBaseInfo = historyBaseInfo,
                onStartExtraction = onStartHistoryExtraction,
                onReadBaseInfo = onReadHistoryBaseInfo,
                onDismiss = onDismissHistoryDialog
        )
    }

    // NormalInfo configuration dialog
    if (showNormalInfoDialog) {
        NormalInfoDialog(
                normalInfoData = normalInfoData,
                normalInfoLoading = normalInfoLoading,
                editValues = normalInfoEditValues,
                onUpdateValue = onUpdateNormalInfoValue,
                onSave = onSaveNormalInfo,
                onRefresh = onReadNormalInfo,
                onDismiss = onDismissNormalInfoDialog
        )
    }

    // Board test dialog
    if (showBoardTestDialog) {
        BoardTestDialog(boardTestResult = boardTestResult, onDismiss = onDismissBoardTestDialog)
    }

    Scaffold(
            topBar = {
                TopAppBar(
                        title = { Text("Refrigerator Device Data Extraction") },
                        colors =
                                TopAppBarDefaults.topAppBarColors(
                                        containerColor = MaterialTheme.colorScheme.primaryContainer
                                )
                )
            }
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp)) {
            // [Section 1] Status
            StatusCard(
                    isConnected = isConnected,
                    isAuthenticated = isAuthenticated,
                    authenticationStatus = authenticationStatus,
                    connectedDeviceMac = connectedDeviceMac,
                    statusMessage = statusMessage,
                    firmwareVersion = firmwareVersion
            )

            Spacer(modifier = Modifier.height(16.dp))

            if (!isConnected) {
                // [Section 2] Scan & Connect
                ScanSection(
                        isScanning = isScanning,
                        scannedDevices = scannedDevices,
                        onStartScan = onStartScan,
                        onStopScan = onStopScan,
                        onConnect = onConnect
                )
            } else {
                // [Section 3] Device Actions
                DeviceOperationSection(
                        isAuthenticated = isAuthenticated,
                        onReadBatchVariables = onReadBatchVariables,
                        onShowParameterDialog = onShowParameterDialog,
                        onShowHistoryDialog = onShowHistoryDialog,
                        onShowNormalInfoDialog = onShowNormalInfoDialog,
                        boardTestRunning = boardTestRunning,
                        onPerformBoardTest = onPerformBoardTest,
                        onDisconnect = onDisconnect
                )

                Spacer(modifier = Modifier.height(16.dp))

                // [Section 4] Data Log
                DataLogSection(receivedData = receivedData)
            }
        }
    }
}

// ==================== Authentication Dialog ====================

@Composable
fun AuthenticationDialog(onAuthenticate: (String) -> Unit, onDismiss: () -> Unit) {
    var password by remember { mutableStateOf("") }

    AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Device Authentication") },
            text = {
                Column {
                    Text("Enter the device password to continue")
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            label = { Text("Password") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                        onClick = {
                            if (password.isNotEmpty()) {
                                onAuthenticate(password)
                            }
                        },
                        enabled = password.isNotEmpty()
                ) { Text("Authenticate") }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
fun StatusCard(
        isConnected: Boolean,
        isAuthenticated: Boolean,
        authenticationStatus: String,
        connectedDeviceMac: String,
        statusMessage: String,
        firmwareVersion: String
) {
    Card(
            modifier = Modifier.fillMaxWidth(),
            colors =
                    CardDefaults.cardColors(
                            containerColor =
                                    when {
                                        !isConnected -> MaterialTheme.colorScheme.surfaceVariant
                                        !isAuthenticated ->
                                                MaterialTheme.colorScheme.tertiaryContainer
                                        else -> MaterialTheme.colorScheme.primaryContainer
                                    }
                    )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(text = statusMessage, style = MaterialTheme.typography.bodyLarge)

            if (isConnected) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                        text = "Device: $connectedDeviceMac",
                        style = MaterialTheme.typography.bodySmall
                )

                // Authentication status
                Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                            text = if (isAuthenticated) "Authenticated" else "Not authenticated",
                            style = MaterialTheme.typography.bodySmall,
                            color =
                                    if (isAuthenticated) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.error
                    )

                    if (authenticationStatus.isNotEmpty()) {
                        Text(
                                text = authenticationStatus,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (firmwareVersion.isNotEmpty()) {
                    Text(
                            text = "Firmware version: $firmwareVersion",
                            style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}

fun parseAddress(address: String): Int {
    return try {
        when {
            address.startsWith("0x", ignoreCase = true) -> address.substring(2).toInt(16)
            else -> address.toInt()
        }
    } catch (e: NumberFormatException) {
        LogHelper.e(TAG, "Invalid address format: $address")
        0
    }
}

@Composable
fun ScanSection(
        isScanning: Boolean,
        scannedDevices: List<ScanResult>,
        onStartScan: () -> Unit,
        onStopScan: () -> Unit,
        onConnect: (String) -> Unit
) {
    Column {
        Button(
                // If scanning, stop; otherwise start.
                onClick = { if (isScanning) onStopScan() else onStartScan() },
                modifier = Modifier.fillMaxWidth()
        ) { Text(if (isScanning) "Stop Scan" else "Start Scan") }

        Spacer(modifier = Modifier.height(8.dp))
        Text(
                text = "Discovered devices (${scannedDevices.size})",
                style = MaterialTheme.typography.titleMedium
        )

        LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(scannedDevices) { result ->
                DeviceCard(scanResult = result, onClick = { onConnect(result.device.address) })
            }
        }
    }
}

@Composable
fun DeviceOperationSection(
        isAuthenticated: Boolean,
        onReadBatchVariables: () -> Unit,
        onShowParameterDialog: () -> Unit,
        onShowHistoryDialog: () -> Unit,
        onShowNormalInfoDialog: () -> Unit,
        boardTestRunning: Boolean,
        onPerformBoardTest: () -> Unit,
        onDisconnect: () -> Unit,
) {
    Column {
        Text(text = "Device Actions", style = MaterialTheme.typography.titleMedium)

        if (!isAuthenticated) {
            Spacer(modifier = Modifier.height(8.dp))
            Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors =
                            CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer
                            )
            ) {
                Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                            text = "Please complete device authentication first",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Firmware actions - currently disabled
        /*
        Button(
            onClick = onReadFirmwareVersion,
            modifier = Modifier.fillMaxWidth(),
            enabled = isAuthenticated
        ) {
            Text("Read Firmware Version")
        }

        Spacer(modifier = Modifier.height(8.dp))
        */

        Spacer(modifier = Modifier.height(8.dp))

        // Parameter read/write
        Button(
                onClick = onShowParameterDialog,
                modifier = Modifier.fillMaxWidth(),
                enabled = isAuthenticated
        ) { Text("Query & Save Parameters") }

        Spacer(modifier = Modifier.height(8.dp))

        Button(
                onClick = onReadBatchVariables,
                modifier = Modifier.fillMaxWidth(),
                enabled = isAuthenticated
        ) { Text("Batch Read NormalInfo Config") }

        Spacer(modifier = Modifier.height(8.dp))

        Button(
                onClick = onShowNormalInfoDialog,
                modifier = Modifier.fillMaxWidth(),
                enabled = isAuthenticated
        ) { Text("Edit NormalInfo Config") }

        Spacer(modifier = Modifier.height(8.dp))

        Button(
                onClick = onShowHistoryDialog,
                modifier = Modifier.fillMaxWidth(),
                enabled = isAuthenticated
        ) { Text("History Data Extraction") }

        Spacer(modifier = Modifier.height(8.dp))

        // Board test button
        Button(
                onClick = onPerformBoardTest,
                modifier = Modifier.fillMaxWidth(),
                enabled = isAuthenticated && !boardTestRunning,
                colors =
                        ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.tertiary
                        )
        ) { Text(if (boardTestRunning) "Board test running..." else "Board Test") }

        Spacer(modifier = Modifier.height(8.dp))
        // Disconnect
        Button(
                onClick = onDisconnect,
                modifier = Modifier.fillMaxWidth(),
                colors =
                        ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error
                        )
        ) { Text("Disconnect") }
    }
}

@Composable
fun DataLogSection(receivedData: List<String>) {
    if (receivedData.isNotEmpty()) {
        Text(text = "Received Data Log", style = MaterialTheme.typography.titleSmall)
        Card(
                modifier = Modifier.fillMaxWidth(),
                colors =
                        CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant
                        )
        ) {
            LazyColumn(modifier = Modifier.fillMaxWidth().height(150.dp).padding(8.dp)) {
                items(receivedData) { data ->
                    Text(
                            text = data,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(vertical = 2.dp)
                    )
                }
            }
        }
    }
}

// ==================== History Extraction Dialog ====================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryExtractionDialog(
        historyExtracting: Boolean,
        historyProgress: Float,
        historyRecords: List<HistoryRow>,
        historyBaseInfo: HistoryBaseInfo?,
        onStartExtraction: (Int, Int) -> Unit,
        onReadBaseInfo: (Int, Int) -> Unit,
        onDismiss: () -> Unit
) {
    var beginTimestamp by remember { mutableStateOf("0") }
    var endTimestamp by remember { mutableStateOf("${System.currentTimeMillis() / 1000}") }

    AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("History Data Extraction") },
            text = {
                Column(modifier = Modifier.fillMaxWidth().heightIn(max = 600.dp)) {
                    // Time range inputs
                    OutlinedTextField(
                            value = beginTimestamp,
                            onValueChange = { beginTimestamp = it },
                            label = { Text("Start Timestamp") },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !historyExtracting
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedTextField(
                            value = endTimestamp,
                            onValueChange = { endTimestamp = it },
                            label = { Text("End Timestamp") },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !historyExtracting
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    // Action buttons
                    Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                                onClick = {
                                    val begin = beginTimestamp.toIntOrNull() ?: 0
                                    val end =
                                            endTimestamp.toIntOrNull()
                                                    ?: (System.currentTimeMillis() / 1000).toInt()
                                    onReadBaseInfo(begin, end)
                                },
                                modifier = Modifier.weight(1f),
                                enabled = !historyExtracting
                        ) { Text("Read Info") }

                        Button(
                                onClick = {
                                    val begin = beginTimestamp.toIntOrNull() ?: 0
                                    val end =
                                            endTimestamp.toIntOrNull()
                                                    ?: (System.currentTimeMillis() / 1000).toInt()
                                    onStartExtraction(begin, end)
                                },
                                modifier = Modifier.weight(1f),
                                enabled = !historyExtracting
                        ) { Text("Start Extraction") }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Base info
                    historyBaseInfo?.let { info ->
                        Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors =
                                        CardDefaults.cardColors(
                                                containerColor =
                                                        MaterialTheme.colorScheme.primaryContainer
                                        )
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text("History Info", style = MaterialTheme.typography.titleSmall)
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                        "Total records: ${info.rowCount}",
                                        style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                        "Record length: ${info.recordLength}",
                                        style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                    }

                    // Progress
                    if (historyExtracting) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text("Progress: ${(historyProgress * 100).toInt()}%")
                            LinearProgressIndicator(
                                    progress = historyProgress,
                                    modifier = Modifier.fillMaxWidth()
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                    }

                    // Extracted records
                    if (historyRecords.isNotEmpty()) {
                        Text(
                                "Extracted ${historyRecords.size} records",
                                style = MaterialTheme.typography.titleSmall
                        )
                        Spacer(modifier = Modifier.height(4.dp))

                        Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors =
                                        CardDefaults.cardColors(
                                                containerColor =
                                                        MaterialTheme.colorScheme.surfaceVariant
                                        )
                        ) {
                            LazyColumn(
                                    modifier = Modifier.fillMaxWidth().height(200.dp).padding(8.dp)
                            ) {
                                items(historyRecords.takeLast(10)) { row ->
                                    Column(
                                            modifier =
                                                    Modifier.fillMaxWidth().padding(vertical = 4.dp)
                                    ) {
                                        // Row number and time
                                        Text(
                                                text = "No.: ${row.rowNumber} | ${row.dateTime}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.primary
                                        )
                                        // Show first 3 variable values
                                        row.values.take(3).forEach { variable ->
                                            Text(
                                                    text =
                                                            "  ${variable.name}: ${variable.formattedValue()}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color =
                                                            MaterialTheme.colorScheme
                                                                    .onSurfaceVariant,
                                                    modifier = Modifier.padding(start = 8.dp)
                                            )
                                        }
                                        if (row.values.size > 3) {
                                            Text(
                                                    text =
                                                            "  ... total ${row.values.size} variables",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color =
                                                            MaterialTheme.colorScheme
                                                                    .onSurfaceVariant,
                                                    modifier = Modifier.padding(start = 8.dp)
                                            )
                                        }
                                    }
                                    Divider(modifier = Modifier.padding(vertical = 2.dp))
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

// ==================== Parameter Dialog ====================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ParameterDialog(
        onQuery: (Int, Int, String, String) -> Unit,
        onSave: (Int, Int, String, String, String) -> Unit,
        onDismiss: () -> Unit,
        queryResult: String,
        saveResult: String
) {
    var selectedTab by remember { mutableStateOf(0) }
    var slaveAddr by remember { mutableStateOf("1") }
    var regAddr by remember { mutableStateOf("0x1000") }
    var regType by remember { mutableStateOf(ModbusConstants.RegisterType.OUTPUT_REGISTER) }
    var dataFormat by remember { mutableStateOf(ModbusConstants.DataFormat.UNSIGNED_16) }
    var inputValue by remember { mutableStateOf("") }
    var expandedRegType by remember { mutableStateOf(false) }
    var expandedDataFormat by remember { mutableStateOf(false) }

    // Register type list
    val regTypes =
            listOf(
                    "Holding Registers (FC03)" to ModbusConstants.RegisterType.OUTPUT_REGISTER,
                    "Input Registers (FC04)" to ModbusConstants.RegisterType.INPUT_REGISTER,
                    "Coils (FC01)" to ModbusConstants.RegisterType.COIL,
                    "Discrete Inputs (FC02)" to ModbusConstants.RegisterType.DISCRETE
            )

    val dataFormats =
            listOf(
                    "Unsigned 16-bit" to ModbusConstants.DataFormat.UNSIGNED_16,
                    "Signed 16-bit" to ModbusConstants.DataFormat.SIGNED_16,
                    "Duration (HH:MM)" to ModbusConstants.DataFormat.DURATION_16,
                    "Time (HH:MM:SS)" to ModbusConstants.DataFormat.TIME_48,
                    "DateTime" to ModbusConstants.DataFormat.DATETIME_48,
                    "ASCII-8" to ModbusConstants.DataFormat.ASCII_8,
                    "ASCII-16" to ModbusConstants.DataFormat.ASCII_16
            )

    AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Query & Save Parameters") },
            text = {
                Column(modifier = Modifier.fillMaxWidth().heightIn(max = 500.dp)) {
                    // Tabs
                    TabRow(selectedTabIndex = selectedTab) {
                        Tab(
                                selected = selectedTab == 0,
                                onClick = { selectedTab = 0 },
                                text = { Text("Query") }
                        )
                        Tab(
                                selected = selectedTab == 1,
                                onClick = { selectedTab = 1 },
                                text = { Text("Save") }
                        )
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Common inputs
                    OutlinedTextField(
                            value = slaveAddr,
                            onValueChange = { slaveAddr = it },
                            label = { Text("Slave Address") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedTextField(
                            value = regAddr,
                            onValueChange = { regAddr = it },
                            label = { Text("Register Address (supports 0x)") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    // Register type dropdown
                    ExposedDropdownMenuBox(
                            expanded = expandedRegType,
                            onExpandedChange = { expandedRegType = !expandedRegType }
                    ) {
                        OutlinedTextField(
                                value = regTypes.find { it.second == regType }?.first
                                                ?: "Holding Registers (FC03)",
                                onValueChange = {},
                                readOnly = true,
                                label = { Text("Register Type") },
                                trailingIcon = {
                                    ExposedDropdownMenuDefaults.TrailingIcon(
                                            expanded = expandedRegType
                                    )
                                },
                                modifier = Modifier.fillMaxWidth().menuAnchor()
                        )
                        ExposedDropdownMenu(
                                expanded = expandedRegType,
                                onDismissRequest = { expandedRegType = false }
                        ) {
                            regTypes.forEach { (name, type) ->
                                DropdownMenuItem(
                                        text = { Text(name) },
                                        onClick = {
                                            regType = type
                                            expandedRegType = false
                                        }
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))

                    // Data format dropdown
                    ExposedDropdownMenuBox(
                            expanded = expandedDataFormat,
                            onExpandedChange = { expandedDataFormat = !expandedDataFormat }
                    ) {
                        OutlinedTextField(
                                value = dataFormats.find { it.second == dataFormat }?.first
                                                ?: "Unsigned 16-bit",
                                onValueChange = {},
                                readOnly = true,
                                label = { Text("Data Format") },
                                trailingIcon = {
                                    ExposedDropdownMenuDefaults.TrailingIcon(
                                            expanded = expandedDataFormat
                                    )
                                },
                                modifier = Modifier.fillMaxWidth().menuAnchor()
                        )
                        ExposedDropdownMenu(
                                expanded = expandedDataFormat,
                                onDismissRequest = { expandedDataFormat = false }
                        ) {
                            dataFormats.forEach { (name, format) ->
                                DropdownMenuItem(
                                        text = { Text(name) },
                                        onClick = {
                                            dataFormat = format
                                            expandedDataFormat = false
                                        }
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Content by tab
                    when (selectedTab) {
                        0 -> {
                            // Query result
                            if (queryResult.isNotEmpty()) {
                                Card(
                                        modifier = Modifier.fillMaxWidth(),
                                        colors =
                                                CardDefaults.cardColors(
                                                        containerColor =
                                                                MaterialTheme.colorScheme
                                                                        .surfaceVariant
                                                )
                                ) {
                                    Text(
                                            text = queryResult,
                                            modifier = Modifier.padding(12.dp),
                                            style = MaterialTheme.typography.bodyMedium
                                    )
                                }
                            }
                        }
                        1 -> {
                            // Save parameter input
                            OutlinedTextField(
                                    value = inputValue,
                                    onValueChange = { inputValue = it },
                                    label = { Text("Parameter Value") },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    placeholder = {
                                        Text(
                                                when (dataFormat) {
                                                    ModbusConstants.DataFormat.DURATION_16 ->
                                                            "e.g. 12:30"
                                                    ModbusConstants.DataFormat.TIME_48 ->
                                                            "e.g. 14:30:00"
                                                    ModbusConstants.DataFormat.DATETIME_48 ->
                                                            "e.g. 2025011814305"
                                                    ModbusConstants.DataFormat.ASCII_8,
                                                    ModbusConstants.DataFormat.ASCII_16 ->
                                                            "e.g. Device001"
                                                    else -> "e.g. 25"
                                                }
                                        )
                                    }
                            )

                            Spacer(modifier = Modifier.height(8.dp))

                            // Save result
                            if (saveResult.isNotEmpty()) {
                                Card(
                                        modifier = Modifier.fillMaxWidth(),
                                        colors =
                                                CardDefaults.cardColors(
                                                        containerColor =
                                                                MaterialTheme.colorScheme
                                                                        .surfaceVariant
                                                )
                                ) {
                                    Text(
                                            text = saveResult,
                                            modifier = Modifier.padding(12.dp),
                                            style = MaterialTheme.typography.bodyMedium
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                        onClick = {
                            val addr = slaveAddr.toIntOrNull() ?: 1
                            val reg = parseAddress(regAddr)

                            when (selectedTab) {
                                0 -> onQuery(addr, reg, regType, dataFormat)
                                1 -> {
                                    if (inputValue.isNotEmpty()) {
                                        onSave(addr, reg, regType, dataFormat, inputValue)
                                    }
                                }
                            }
                        }
                ) { Text(if (selectedTab == 0) "Query" else "Save") }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
fun DeviceCard(scanResult: ScanResult, onClick: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current

    Card(
            modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            val deviceName =
                    if (ActivityCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.BLUETOOTH_CONNECT
                            ) == PackageManager.PERMISSION_GRANTED
                    ) {
                        scanResult.device.name ?: "Unknown device"
                    } else {
                        "Unknown device (insufficient permissions)"
                    }

            Text(text = deviceName, style = MaterialTheme.typography.titleSmall)
            Text(
                    text = scanResult.device.address,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                    text = "Signal strength: ${scanResult.rssi} dBm",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// ==================== Board Test Result Dialog ====================

@Composable
fun BoardTestDialog(
        boardTestResult: com.ecombell.extraction.sdk.models.BoardTestResult?,
        onDismiss: () -> Unit
) {
    AlertDialog(
            onDismissRequest = onDismiss,
            title = {
                Text(
                        text =
                                if (boardTestResult?.testPassed == true) "Board Test Passed"
                                else "Board Test Failed",
                        style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    boardTestResult?.let { result ->
                        // Details
                        Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors =
                                        CardDefaults.cardColors(
                                                containerColor =
                                                        if (result.testPassed)
                                                                MaterialTheme.colorScheme
                                                                        .primaryContainer
                                                        else
                                                                MaterialTheme.colorScheme
                                                                        .errorContainer
                                        )
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Text(
                                        text = result.details,
                                        style = MaterialTheme.typography.bodyLarge
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        // Test item details
                        Text("Test Item Details", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(8.dp))

                        // Button status
                        TestItemRow("Button test", result.keyStatus.all { it.value == 1 })
                        result.keyStatus.forEach { (key, value) ->
                            Text(
                                    text = "  - $key: ${if (value == 1) "✓ OK" else "✗ Error"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(start = 16.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(4.dp))

                        // Door switch
                        val doorValid = result.doorSwitch == 0x00 || result.doorSwitch == 0x01
                        TestItemRow(
                                "Door switch",
                                doorValid,
                                "Status: 0x${result.doorSwitch.toString(16).uppercase()}"
                        )

                        // Relay
                        TestItemRow(
                                "Relay",
                                result.relay == 0x0F,
                                "Expected: 0x0F, Actual: 0x${result.relay.toString(16).uppercase()}"
                        )

                        // PWM
                        TestItemRow(
                                "PWM",
                                result.pwm == 0x01,
                                "Expected: 0x01, Actual: 0x${result.pwm.toString(16).uppercase()}"
                        )

                        // Communication port
                        TestItemRow("Communication port", result.commPort.all { it.value == 1 })
                        result.commPort.forEach { (port, value) ->
                            Text(
                                    text = "  - $port: ${if (value == 1) "✓ OK" else "✗ Error"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(start = 16.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(4.dp))

                        // Temperature sensor
                        TestItemRow("Temperature sensor", result.tempSensor.all { it.value == 1 })
                        result.tempSensor.forEach { (sensor, value) ->
                            Text(
                                    text = "  - $sensor: ${if (value == 1) "✓ OK" else "✗ Error"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(start = 16.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        // Current/voltage
                        Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors =
                                        CardDefaults.cardColors(
                                                containerColor =
                                                        MaterialTheme.colorScheme.surfaceVariant
                                        )
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text("Measurements", style = MaterialTheme.typography.titleSmall)
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                        "Current: ${result.current}",
                                        style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                        "Voltage: ${result.voltage}",
                                        style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }
                    }
                            ?: run { Text("No test result") }
                }
            },
            confirmButton = { Button(onClick = onDismiss) { Text("OK") } }
    )
}

@Composable
fun TestItemRow(name: String, passed: Boolean, details: String = "") {
    Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
                text = if (passed) "✓" else "✗",
                style = MaterialTheme.typography.bodyLarge,
                color =
                        if (passed) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.error,
                modifier = Modifier.width(24.dp)
        )
        Column {
            Text(text = name, style = MaterialTheme.typography.bodyMedium)
            if (details.isNotEmpty()) {
                Text(
                        text = details,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

// ==================== NormalInfo Configuration Dialog ====================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NormalInfoDialog(
        normalInfoData: List<VariableValue>,
        normalInfoLoading: Boolean,
        editValues: Map<String, String>,
        onUpdateValue: (String, String) -> Unit,
        onSave: () -> Unit,
        onRefresh: () -> Unit,
        onDismiss: () -> Unit
) {
    AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("NormalInfo Config Group") },
            text = {
                Column(modifier = Modifier.fillMaxWidth().heightIn(max = 600.dp)) {
                    // Action buttons
                    Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                                onClick = onRefresh,
                                modifier = Modifier.weight(1f),
                                enabled = !normalInfoLoading
                        ) { Text("Refresh") }

                        Button(
                                onClick = onSave,
                                modifier = Modifier.weight(1f),
                                enabled = !normalInfoLoading && normalInfoData.isNotEmpty()
                        ) { Text("Batch Save") }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Loading indicator
                    if (normalInfoLoading) {
                        Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Center
                        ) { CircularProgressIndicator() }
                    } else if (normalInfoData.isEmpty()) {
                        Text(
                                "No data. Tap Refresh to load the configuration.",
                                modifier = Modifier.fillMaxWidth(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        // Parameter list
                        LazyColumn(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            items(normalInfoData.sortedBy { it.address }) { variable ->
                                val currentValue = editValues[variable.id] ?: ""

                                Card(
                                        modifier = Modifier.fillMaxWidth(),
                                        colors =
                                                CardDefaults.cardColors(
                                                        containerColor =
                                                                MaterialTheme.colorScheme
                                                                        .surfaceVariant
                                                )
                                ) {
                                    Column(modifier = Modifier.padding(12.dp)) {
                                        Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                    text = variable.name,
                                                    style = MaterialTheme.typography.titleSmall
                                            )
                                            Text(
                                                    text =
                                                            "0x${variable.address.toString(16).uppercase()}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.primary
                                            )
                                        }

                                        Spacer(modifier = Modifier.height(8.dp))

                                        OutlinedTextField(
                                                value = currentValue,
                                                onValueChange = { onUpdateValue(variable.id, it) },
                                                label = { Text("Value") },
                                                modifier = Modifier.fillMaxWidth(),
                                                singleLine = true,
                                                trailingIcon = {
                                                    if (!variable.unit.isNullOrEmpty()) {
                                                        Text(
                                                                text = variable.unit!!,
                                                                style =
                                                                        MaterialTheme.typography
                                                                                .bodySmall,
                                                                modifier =
                                                                        Modifier.padding(end = 8.dp)
                                                        )
                                                    }
                                                },
                                                placeholder = {
                                                    Text(
                                                            when (variable.dataFormat) {
                                                                ModbusConstants.DataFormat
                                                                        .DURATION_16 -> "HH:MM"
                                                                ModbusConstants.DataFormat
                                                                        .TIME_48 -> "HH:MM:SS"
                                                                ModbusConstants.DataFormat
                                                                        .DATETIME_48 ->
                                                                        "YYYYMMDDHHMMss"
                                                                ModbusConstants.DataFormat.ASCII_8,
                                                                ModbusConstants.DataFormat
                                                                        .ASCII_16 -> "Text"
                                                                else -> "Numeric"
                                                            }
                                                    )
                                                }
                                        )

                                        Text(
                                                text = "Format: ${variable.dataFormat}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(top = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}
