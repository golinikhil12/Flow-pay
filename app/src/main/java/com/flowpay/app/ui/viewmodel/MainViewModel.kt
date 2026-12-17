package com.flowpay.app.ui.viewmodel

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.flowpay.app.data.local.FlowPayDatabase
import com.flowpay.app.data.local.entity.NotificationEntity
import com.flowpay.app.data.local.entity.UserEntity
import com.flowpay.app.data.repository.UserPreferencesRepository
import com.flowpay.app.engine.OfflineSyncManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val db = FlowPayDatabase.getDatabase(application)
    private val userDao = db.userDao()
    private val transactionDao = db.transactionDao()
    private val notificationDao = db.notificationDao()
    private val connectivityManager = application.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val _hasInternet = MutableStateFlow(hasValidatedInternet())
    val hasInternet: StateFlow<Boolean> = _hasInternet.asStateFlow()

    private val connectivityCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            _hasInternet.value = hasValidatedInternet()
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            _hasInternet.value = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }

        override fun onLost(network: Network) {
            _hasInternet.value = hasValidatedInternet()
        }
    }

    val prefsRepo = UserPreferencesRepository(application)
    val syncManager = OfflineSyncManager(transactionDao, userDao, notificationDao)

    val activeUserId: StateFlow<String> = prefsRepo.activeUserIdFlow.stateIn(
        viewModelScope, SharingStarted.Eagerly, "user_1"
    )

    val isDarkMode: StateFlow<Boolean> = prefsRepo.isDarkModeFlow.stateIn(
        viewModelScope, SharingStarted.Eagerly, false
    )

    val isOfflineMode: StateFlow<Boolean> = prefsRepo.isOfflineModeFlow.stateIn(
        viewModelScope, SharingStarted.Eagerly, false
    )

    private val _currentUser = MutableStateFlow<UserEntity?>(null)
    val currentUser: StateFlow<UserEntity?> = _currentUser.asStateFlow()

    private val _notifications = MutableStateFlow<List<NotificationEntity>>(emptyList())
    val notifications: StateFlow<List<NotificationEntity>> = _notifications.asStateFlow()

    private val _pendingOfflineCount = MutableStateFlow(0)
    val pendingOfflineCount: StateFlow<Int> = _pendingOfflineCount.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    init {
        runCatching { connectivityManager.registerDefaultNetworkCallback(connectivityCallback) }
        // Observe active user changes
        viewModelScope.launch {
            activeUserId.collectLatest { userId ->
                userDao.getUserByIdFlow(userId).collectLatest { user ->
                    _currentUser.value = user
                }
            }
        }

        // Observe notifications
        viewModelScope.launch {
            activeUserId.collectLatest { userId ->
                notificationDao.getNotificationsFlow(userId).collectLatest { list ->
                    _notifications.value = list
                }
            }
        }

        // Observe pending offline transactions
        viewModelScope.launch {
            activeUserId.collectLatest { userId ->
                val user = userDao.getUserById(userId)
                transactionDao.getPendingOfflineTransactionsFlow(user?.upiId.orEmpty()).collectLatest { list ->
                    _pendingOfflineCount.value = list.size
                }
            }
        }

        // Returning online only prepares queued demo requests for future reconciliation.
        viewModelScope.launch {
            var wasOffline = false
            isOfflineMode.collectLatest { offline ->
                if (wasOffline && !offline) {
                    // No transfer or receiver credit is implied by restored connectivity.
                    val count = syncManager.syncPendingTransactions(_currentUser.value?.upiId.orEmpty())
                    if (count > 0) {
                        _toastMessage.value = "$count demo request(s) are awaiting reconciliation. No transfer was confirmed."
                    }
                }
                wasOffline = offline
            }
        }
    }

    private fun hasValidatedInternet(): Boolean {
        val active = connectivityManager.activeNetwork ?: return false
        val capabilities = connectivityManager.getNetworkCapabilities(active) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    override fun onCleared() {
        runCatching { connectivityManager.unregisterNetworkCallback(connectivityCallback) }
        super.onCleared()
    }

    fun toggleOfflineMode() {
        viewModelScope.launch {
            val nextState = !isOfflineMode.value
            prefsRepo.setOfflineMode(nextState)
            if (nextState) {
                _toastMessage.value = "Offline demo mode enabled. Only registered FlowPay demo accounts are supported."
            } else {
                _toastMessage.value = "Online demo mode restored. Queued requests still need authorized reconciliation."
            }
        }
    }

    fun toggleDarkMode() {
        viewModelScope.launch {
            prefsRepo.setDarkMode(!isDarkMode.value)
        }
    }

    fun manualSyncNow() {
        viewModelScope.launch {
            val count = syncManager.syncPendingTransactions(_currentUser.value?.upiId.orEmpty())
            if (count > 0) {
                _toastMessage.value = "$count demo request(s) marked awaiting reconciliation. No settlement was confirmed."
            } else {
                _toastMessage.value = "No pending demo requests to prepare for reconciliation."
            }
        }
    }

    fun clearToast() {
        _toastMessage.value = null
    }
}
