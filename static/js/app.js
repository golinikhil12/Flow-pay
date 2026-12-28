let qrStream = null;
let qrScanActive = false;

document.addEventListener('DOMContentLoaded', () => {
    try {
        const accountKey = document.body.dataset.accountKey;
        if (accountKey && accountKey !== 'local-user') localStorage.setItem('flowpay:last-account-key', accountKey);
        if (document.body.dataset.authenticated === 'true') localStorage.setItem('flowpay:last-authenticated', 'true');
    } catch (_) { /* Offline requests still remain usable for the current page. */ }
    const initializers = [
        initSplash, initPullToRefresh, initOfflinePagePrecache, initAuthSwitch, initNetworkStatus, initOfflineBackgroundSync,
        initDashboardSearch, initHistoryTools, initSavedContacts, initLocalMoneyTools,
        initPaymentForm, initPaymentModeStatus, initServiceActions, initReceivingTools,
        initOfflineSync, initOfflinePayments, initPrintReport, updateSyncTimestamp,
        initFlowPayV2Modules
    ];
    initializers.forEach(fn => {
        try { fn(); } catch (err) { console.error('FlowPay init error:', fn.name, err); }
    });
});

function initOfflinePagePrecache() {
    if (!navigator.onLine || document.body.dataset.authenticated !== 'true' || !('caches' in window)) return;
    const pages = ['/', '/home', '/tap-to-pay', '/history', '/reconcile'];
    window.setTimeout(() => {
        caches.open('flowpay-static-shell-v25').then(cache => {
            pages.forEach(p => {
                fetch(p, { credentials: 'same-origin' }).then(res => {
                    if (res && res.ok && !res.redirected) cache.put(p, res.clone());
                }).catch(() => {});
            });
        }).catch(() => {});
    }, 600);
}

function initPullToRefresh() {
    const indicator = document.getElementById('fp-pull-refresh');
    const textEl = document.getElementById('fp-pull-text');
    if (!indicator) return;
    let startY = 0;
    let pulling = false;
    let triggered = false;
    document.addEventListener('touchstart', (e) => {
        if (window.scrollY <= 0 && e.touches && e.touches.length === 1) {
            startY = e.touches[0].clientY;
            pulling = true;
            triggered = false;
        }
    }, { passive: true });
    document.addEventListener('touchmove', (e) => {
        if (!pulling || !e.touches || e.touches.length !== 1) return;
        const dy = e.touches[0].clientY - startY;
        if (dy > 28 && window.scrollY <= 0) {
            indicator.classList.remove('hidden');
            if (dy > 82) {
                triggered = true;
                if (textEl) textEl.textContent = 'Release to refresh…';
            } else {
                triggered = false;
                if (textEl) textEl.textContent = 'Pull down to refresh';
            }
        }
    }, { passive: true });
    document.addEventListener('touchend', () => {
        if (!pulling) return;
        pulling = false;
        if (triggered) {
            if (textEl) textEl.textContent = 'Refreshing…';
            window.location.reload();
        } else {
            indicator.classList.add('hidden');
        }
    }, { passive: true });
}

function initSplash() {
    const splash = document.getElementById('app-splash');
    if (!splash) return;
    try {
        if (sessionStorage.getItem('flowpay-launched')) {
            splash.remove();
            return;
        }
        sessionStorage.setItem('flowpay-launched', '1');
    } catch (_) { /* Keep the launch screen usable when browser storage is unavailable. */ }
    window.setTimeout(() => splash.classList.add('splash-dismissed'), 850);
    window.setTimeout(() => splash.remove(), 1350);
}

function initAuthSwitch() {
    const switchButton = document.getElementById('auth-switch');
    if (!switchButton || switchButton.dataset.bound === 'true') return;
    switchButton.dataset.bound = 'true';
    switchButton.addEventListener('click', () => {
        const signingUp = document.getElementById('signup-form').classList.contains('hidden');
        document.getElementById('signin-form').classList.toggle('hidden', signingUp);
        document.getElementById('signup-form').classList.toggle('hidden', !signingUp);
        switchButton.textContent = signingUp ? 'Sign in to an existing account' : 'Create a new account';
        switchButton.setAttribute('aria-controls', signingUp ? 'signup-form' : 'signin-form');
        document.querySelector('.login-card')?.classList.toggle('is-signup', signingUp);
    });
}

function initTheme() {
    let dark = false;
    try { dark = localStorage.getItem('flowpay-theme') === 'dark'; } catch (_) { /* Use light theme when storage is blocked. */ }
    document.body.classList.toggle('theme-dark', dark);
    const button = document.getElementById('theme-toggle');
    if (!button) return;
    updateThemeButton(button, dark);
    button.addEventListener('click', () => {
        dark = !document.body.classList.contains('theme-dark');
        document.body.classList.toggle('theme-dark', dark);
        try { localStorage.setItem('flowpay-theme', dark ? 'dark' : 'light'); } catch (_) { /* Theme remains active for this page. */ }
        updateThemeButton(button, dark);
    });
}

function updateThemeButton(button, dark) {
    button.setAttribute('aria-label', `Switch to ${dark ? 'light' : 'dark'} theme`);
    const icon = button.querySelector('i');
    if (icon) icon.className = dark ? 'fa-solid fa-sun' : 'fa-solid fa-moon';
    const label = button.querySelector('span');
    if (label) label.textContent = dark ? 'Light' : 'Dark';
}

function initNetworkStatus() {
    const banner = document.getElementById('network-banner');
    const onlineLabel = document.getElementById('online-label');
    const update = () => {
        const online = navigator.onLine;
        if (banner) banner.classList.toggle('hidden', online);
        if (onlineLabel) onlineLabel.textContent = online ? 'Online' : 'Offline';
        document.body.classList.toggle('is-offline', !online);
    };
    window.addEventListener('online', update);
    window.addEventListener('offline', update);
    update();
}

let offlineSyncPromise = null;
function getOfflineAccountKey() {
    return document.body.dataset.accountKey || 'local-user';
}
function getOfflineQueueKey() {
    return 'flowpay:offline-requests:' + getOfflineAccountKey();
}
function getOfflineHistoryKey() {
    return 'flowpay:offline-tx-history:' + getOfflineAccountKey();
}
function getPendingOfflineQueue() {
    try {
        const list = JSON.parse(localStorage.getItem(getOfflineQueueKey()) || '[]');
        return Array.isArray(list) ? list.filter(item => item && typeof item.id === 'string' && !item.syncedAt) : [];
    } catch (_) {
        return [];
    }
}
function recordOfflineHistory(tx) {
    if (!tx || !tx.id) return;
    try {
        const key = getOfflineHistoryKey();
        const existing = JSON.parse(localStorage.getItem(key) || '[]');
        const filtered = (Array.isArray(existing) ? existing : []).filter(row => row && row.id !== tx.id);
        filtered.unshift(tx);
        localStorage.setItem(key, JSON.stringify(filtered.slice(0, 60)));
    } catch (_) {}
}
function markOfflineHistorySynced(id, status) {
    try {
        const key = getOfflineHistoryKey();
        const existing = JSON.parse(localStorage.getItem(key) || '[]');
        if (!Array.isArray(existing)) return;
        const updated = existing.map(row => (row && row.id === id) ? { ...row, status: status || 'provider_confirmed', syncedAt: new Date().toISOString() } : row);
        localStorage.setItem(key, JSON.stringify(updated));
    } catch (_) {}
}
function getOfflineHistory() {
    try {
        const list = JSON.parse(localStorage.getItem(getOfflineHistoryKey()) || '[]');
        return Array.isArray(list) ? list : [];
    } catch (_) {
        return [];
    }
}

function getOfflineDeadlineKey() {
    return 'flowpay:reconcile-deadline:' + getOfflineAccountKey();
}
function startOfflineReconcileTimer() {
    try {
        const key = getOfflineDeadlineKey();
        if (!localStorage.getItem(key)) {
            localStorage.setItem(key, String(Date.now() + 30 * 60 * 1000));
        }
    } catch (_) {}
}
function clearOfflineReconcileTimer() {
    try { localStorage.removeItem(getOfflineDeadlineKey()); } catch (_) {}
}
function updateHomeCautionBanner() {
    const banner = document.getElementById('home-caution-timer-banner');
    const cdEl = document.getElementById('home-caution-countdown');
    if (!banner || !cdEl) return;
    const pending = getPendingOfflineQueue();
    let deadline = 0;
    try { deadline = parseInt(localStorage.getItem(getOfflineDeadlineKey()) || '0', 10) || 0; } catch (_) {}
    if (!pending.length && !deadline) {
        banner.classList.add('hidden');
        return;
    }
    if (!deadline && pending.length > 0) {
        deadline = Date.now() + 30 * 60 * 1000;
        try { localStorage.setItem(getOfflineDeadlineKey(), String(deadline)); } catch (_) {}
    }
    banner.classList.remove('hidden');
    const remMs = Math.max(0, deadline - Date.now());
    const mins = Math.floor(remMs / 60000);
    const secs = Math.floor((remMs % 60000) / 1000);
    cdEl.textContent = remMs > 0
        ? (String(mins).padStart(2, '0') + ':' + String(secs).padStart(2, '0'))
        : '00:00 (Overdue — Extra charges may apply)';
}

function initOfflineBackgroundSync() {
    const sync = () => { syncSavedOfflineRequests(); };
    window.addEventListener('online', sync);
    window.addEventListener('focus', sync);
    document.addEventListener('visibilitychange', () => {
        if (document.visibilityState === 'visible') sync();
    });
    window.setTimeout(sync, 300);
    updateHomeCautionBanner();
    window.setInterval(() => {
        updateHomeCautionBanner();
        if (navigator.onLine && getPendingOfflineQueue().length > 0) sync();
    }, 1000);
}

async function syncSavedOfflineRequests() {
    if (!navigator.onLine) return 0;
    let authenticated = document.body.dataset.authenticated === 'true';
    try { authenticated = authenticated || localStorage.getItem('flowpay:last-authenticated') === 'true'; } catch (_) {}
    if (!authenticated) return 0;
    if (offlineSyncPromise) return offlineSyncPromise;

    const pending = getPendingOfflineQueue();
    if (!pending.length) return 0;

    const banner = document.getElementById('auto-reconcile-banner');
    const titleEl = document.getElementById('auto-reconcile-title');
    const copyEl = document.getElementById('auto-reconcile-copy');
    if (banner) {
        banner.classList.remove('hidden');
        if (titleEl) titleEl.innerHTML = '<i class="fa-solid fa-arrows-rotate fa-spin"></i> Auto-Reconciling ' + pending.length + ' Offline Payment(s)…';
        if (copyEl) copyEl.textContent = 'Automatic sync is enforced so offline transactions cannot be skipped.';
    }

    offlineSyncPromise = (async () => {
        let allItems = [];
        try { allItems = JSON.parse(localStorage.getItem(getOfflineQueueKey()) || '[]'); } catch (_) { allItems = []; }
        if (!Array.isArray(allItems)) allItems = [];
        let remaining = [];
        let synced = 0;

        for (const item of allItems) {
            if (!item || typeof item.id !== 'string' || item.syncedAt) continue;
            try {
                const endpoint = item.kind === 'offline_request' ? '/api/offline/sync' : '/api/offline/tap-send';
                const response = await fetch(endpoint, {
                    method: 'POST',
                    credentials: 'same-origin',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify(item)
                });
                const data = await response.json();
                if (response.ok && (data.success || response.status === 409)) {
                    synced++;
                    markOfflineHistorySynced(item.id, data.status || 'provider_confirmed');
                } else {
                    remaining.push(item);
                }
            } catch (_) {
                remaining.push(item);
            }
        }

        try { localStorage.setItem(getOfflineQueueKey(), JSON.stringify(remaining)); } catch (_) {}

        if (synced > 0) {
            try { await fetch('/api/offline/reconcile', { method: 'POST', credentials: 'same-origin' }); } catch (_) {}
            try { localStorage.removeItem('flowpay:offline-reserved:' + getOfflineAccountKey()); } catch (_) {}
            if (remaining.length === 0) clearOfflineReconcileTimer();
            updateHomeCautionBanner();
            showToast('Auto-Reconciled', synced + ' offline payment(s) synced & settled automatically.', 'success');
        }

        if (banner) {
            if (remaining.length === 0) {
                banner.classList.add('hidden');
            } else {
                if (titleEl) titleEl.innerHTML = '<i class="fa-solid fa-triangle-exclamation"></i> Reconciliation Required (' + remaining.length + ' pending)';
                if (copyEl) copyEl.textContent = 'Finish reconciling pending offline payments before making new transfers.';
            }
        }
        return synced;
    })();
    try { return await offlineSyncPromise; } finally { offlineSyncPromise = null; }
}

window.FlowPayAutoReconcile = {
    syncNow: syncSavedOfflineRequests,
    getPendingCount: () => getPendingOfflineQueue().length,
    startReconcileTimer: startOfflineReconcileTimer,
    clearReconcileTimer: clearOfflineReconcileTimer,
    recordOfflineHistory,
    getOfflineHistory,
    ensureReconciledBeforePay: async () => {
        if (!navigator.onLine) return true;
        if (getPendingOfflineQueue().length === 0) return true;
        await syncSavedOfflineRequests();
        if (getPendingOfflineQueue().length > 0) {
            showToast('Reconciliation Required', 'Pending offline transactions must be reconciled before making a new payment.', 'error');
            window.location.href = '/reconcile';
            return false;
        }
        return true;
    }
};

function initOfflineSync() {
    const button = document.getElementById('sync-now');
    if (!button) return;
    button.addEventListener('click', () => {
        if (!navigator.onLine) {
            showToast('Still offline', 'Connect to the internet before refreshing account data.', 'error');
            return;
        }
        window.location.reload();
    });
}

function initOfflinePayments() {
    const root = document.getElementById('offline-payments');
    if (!root) return;
    const key = 'offline-requests';
    const localList = document.getElementById('offline-local-list');
    const serverList = document.getElementById('offline-server-list');
    const incomingList = document.getElementById('offline-incoming-list');
    const ownUpi = root.dataset.userUpi || '';
    const ownUpiLabel = document.getElementById('offline-own-upi');
    if (ownUpiLabel) ownUpiLabel.textContent = ownUpi ? `Your registered UPI ID: ${ownUpi}` : 'Add your UPI ID in Profile before syncing requests.';

    const read = () => readLocalCollection(key).filter(item => item && typeof item.id === 'string');
    const save = records => writeLocalCollection(key, records);
    const setConnection = () => {
        const label = document.getElementById('offline-connection');
        if (label) label.textContent = navigator.onLine ? 'Online' : 'Offline';
    };
    const renderLocal = () => {
        if (!localList) return;
        const rows = read();
        const unsynced = rows.filter(item => !item.syncedAt).length;
        document.getElementById('offline-pending-count').textContent = String(unsynced);
        localList.replaceChildren();
        if (!rows.length) {
            const empty = document.createElement('p'); empty.className = 'text-secondary'; empty.textContent = 'No offline requests saved.'; localList.append(empty); renderIncoming(); return;
        }
        rows.forEach(item => {
            const card = document.createElement('article'); card.className = 'local-record-card offline-record';
            const heading = document.createElement('div'); heading.className = 'local-record-heading';
            const detail = document.createElement('div');
            const recipient = document.createElement('strong'); recipient.textContent = `${item.recipient_name} · ${formatINR(item.amount)}`;
            const upi = document.createElement('span'); upi.textContent = item.recipient_upi;
            const status = document.createElement('span'); status.className = 'offline-local-status';
            status.textContent = item.serverStatus ? `Server: ${item.serverStatus.replaceAll('_', ' ')}` : 'Pending sync · local only';
            detail.append(recipient, upi, status); heading.append(detail); card.append(heading);
            const ref = document.createElement('small'); ref.className = 'field-hint'; ref.textContent = `Reference ${item.id}`; card.append(ref);
            const share = document.createElement('button'); share.type = 'button'; share.className = 'text-action offline-share-request'; share.dataset.requestId = item.id; share.textContent = 'Share request file'; card.append(share);
            localList.append(card);
        });
        renderIncoming();
    };
    const renderIncoming = () => {
        if (!incomingList) return;
        incomingList.replaceChildren();
        readLocalCollection('offline-incoming').forEach(item => {
            const card = document.createElement('article'); card.className = 'local-record-card offline-record';
            const title = document.createElement('strong'); title.textContent = `Imported request · ${formatINR(item.amount)}`;
            const sender = document.createElement('span'); sender.textContent = `Claimed sender: ${item.sender_upi}`;
            const info = document.createElement('p'); info.className = 'field-hint'; info.textContent = `Reference ${item.id}. This file is not authenticated. Once the sender syncs it, review the matching request in Supabase records while online.`;
            card.append(title, sender, info); incomingList.append(card);
        });
    };
    const renderServer = rows => {
        if (!serverList) return;
        serverList.replaceChildren();
        if (!rows?.length) {
            const empty = document.createElement('p'); empty.className = 'text-secondary'; empty.textContent = 'No server-synced requests yet.'; serverList.append(empty); return;
        }
        rows.forEach(item => {
            const incoming = item.recipient_id === root.dataset.userId;
            const card = document.createElement('article'); card.className = 'local-record-card offline-record';
            const header = document.createElement('div'); header.className = 'local-record-heading';
            const who = document.createElement('strong'); who.textContent = incoming ? `${item.sender_name} sent a request` : `Request to ${item.recipient_name}`;
            const amount = document.createElement('strong'); amount.textContent = formatINR(item.amount);
            header.append(who, amount); card.append(header);
            const info = document.createElement('span'); info.textContent = incoming ? item.sender_upi : item.recipient_upi; card.append(info);
            if (item.note) { const note = document.createElement('span'); note.textContent = `Note: ${item.note}`; card.append(note); }
            const state = document.createElement('span'); state.className = `offline-server-status status-${item.status}`; state.textContent = item.status.replaceAll('_', ' '); card.append(state);
            const ref = document.createElement('small'); ref.className = 'field-hint'; ref.textContent = `Reference ${item.id}`; card.append(ref);
            if (incoming && item.status === 'awaiting_receiver') {
                const actions = document.createElement('div'); actions.className = 'offline-response-actions';
                [['accept', 'Accept demo request'], ['reject', 'Reject']].forEach(([response, label]) => {
                    const button = document.createElement('button'); button.type = 'button'; button.className = response === 'accept' ? 'btn btn-primary btn-sm' : 'btn btn-light-outline btn-sm'; button.textContent = label; button.dataset.offlineResponse = response; button.dataset.requestId = item.id; actions.append(button);
                });
                card.append(actions);
            }
            if (item.status === 'simulated_success') {
                const disclosure = document.createElement('p'); disclosure.className = 'field-hint'; disclosure.textContent = 'Supabase processed a demo ledger entry. No bank or UPI funds moved.'; card.append(disclosure);
            }
            serverList.append(card);
        });
    };
    const refreshWallet = async () => {
        const balance = document.getElementById('demo-balance');
        try {
            const response = await fetch('/api/offline/wallet', { credentials: 'same-origin' });
            const data = await response.json();
            if (!response.ok || !data.success) throw new Error(data.message || 'Unavailable');
            balance.textContent = formatINR(data.balance);
        } catch (_) { balance.textContent = 'Unavailable'; }
    };
    const refreshServer = async () => {
        const message = document.getElementById('offline-server-message');
        if (!navigator.onLine) { message.textContent = 'Connect to the internet to load Supabase requests.'; return; }
        try {
            const response = await fetch('/api/offline/requests', { credentials: 'same-origin' });
            const data = await response.json();
            if (!response.ok || !data.success) throw new Error(data.message || 'Unavailable');
            message.textContent = 'Requests stored by Supabase for your account.';
            renderServer(data.requests);
            const serverById = new Map((data.requests || []).map(item => [item.id, item.status]));
            const local = read();
            const updated = local.map(item => serverById.has(item.id) ? { ...item, syncedAt: item.syncedAt || new Date().toISOString(), serverStatus: serverById.get(item.id) } : item);
            if (JSON.stringify(local) !== JSON.stringify(updated)) { save(updated); renderLocal(); }
            await refreshWallet();
        } catch (error) { message.textContent = error.message || 'Could not load server requests.'; }
    };
    const syncQueue = async () => {
        setConnection();
        if (!navigator.onLine) return;
        const button = document.getElementById('offline-sync-now'); button.disabled = true;
        await syncSavedOfflineRequests();
        button.disabled = false; renderLocal(); await refreshServer();
    };
    document.getElementById('offline-request-form')?.addEventListener('submit', event => {
        event.preventDefault();
        const amount = Number(document.getElementById('offline-amount').value);
        const recipientUpi = document.getElementById('offline-recipient-upi').value.trim();
        const recipientName = document.getElementById('offline-recipient-name').value.trim();
        if (!Number.isFinite(amount) || amount <= 0 || amount > 100000 || !/^[A-Za-z0-9._-]{2,}@[A-Za-z0-9.-]{2,}$/.test(recipientUpi)) {
            showToast('Check the request details', 'Use a valid UPI ID and an amount from ₹0.01 to ₹1,00,000.', 'error'); return;
        }
        const record = { id: makeLocalId(), recipient_upi: recipientUpi, recipient_name: recipientName, amount: amount.toFixed(2), note: document.getElementById('offline-note').value.trim(), created_offline_at: new Date().toISOString() };
        const records = read();
        if (records.length >= 100) { showToast('Device queue is full', 'Sync or review the saved requests before adding another.', 'error'); return; }
        records.unshift(record);
        if (save(records)) {
            event.currentTarget.reset(); renderLocal();
            showToast('Saved as pending offline', 'No money moved. Sync it online for recipient review.', 'success');
            if (navigator.onLine) syncQueue();
        }
    });
    localList?.addEventListener('click', async event => {
        const button = event.target.closest('.offline-share-request');
        if (!button) return;
        const item = read().find(row => row.id === button.dataset.requestId);
        if (!item) return;
        const pack = { kind: 'flowpay-offline-demo-request', version: 1, id: item.id, recipient_upi: item.recipient_upi, recipient_name: item.recipient_name, sender_upi: ownUpi, amount: item.amount, note: item.note, created_offline_at: item.created_offline_at };
        const file = new File([JSON.stringify(pack, null, 2)], `flowpay-request-${item.id}.json`, { type: 'application/json' });
        try {
            if (navigator.share && navigator.canShare?.({ files: [file] })) await navigator.share({ title: 'FlowPay demo request', files: [file] });
            else {
                const url = URL.createObjectURL(file); const anchor = document.createElement('a'); anchor.href = url; anchor.download = file.name; anchor.click(); URL.revokeObjectURL(url);
                showToast('Request file downloaded', 'Share the JSON file using your device’s nearby sharing feature. It is not proof of identity or payment.', 'success');
            }
        } catch (_) { /* Share sheet dismissed. Keep the local request unchanged. */ }
    });
    document.getElementById('offline-import-file')?.addEventListener('change', async event => {
        const file = event.currentTarget.files?.[0];
        if (!file) return;
        try {
            if (file.size > 16384) throw new Error('That request file is too large.');
            const pack = JSON.parse(await file.text());
            if (pack.kind !== 'flowpay-offline-demo-request' || pack.version !== 1 || !/^[0-9a-f-]{36}$/i.test(pack.id)
                || !/^[A-Za-z0-9._-]{2,}@[A-Za-z0-9.-]{2,}$/.test(pack.recipient_upi || '')
                || !/^[A-Za-z0-9._-]{2,}@[A-Za-z0-9.-]{2,}$/.test(pack.sender_upi || '')
                || !/^\d+(\.\d{1,2})?$/.test(String(pack.amount)) || !Number.isFinite(Number(pack.amount)) || Number(pack.amount) <= 0 || Number(pack.amount) > 100000) {
                throw new Error('This file is not a valid FlowPay demo request.');
            }
            if (ownUpi && pack.recipient_upi.toLowerCase() !== ownUpi.toLowerCase()) throw new Error('This request is addressed to a different UPI ID.');
            const records = readLocalCollection('offline-incoming');
            if (records.length >= 100 && !records.some(row => row.id === pack.id)) throw new Error('This device already has 100 imported requests. Review existing ones before importing more.');
            if (!records.some(row => row.id === pack.id)) records.unshift({ id: pack.id, sender_upi: pack.sender_upi, recipient_upi: pack.recipient_upi, amount: Number(pack.amount), importedAt: new Date().toISOString() });
            if (writeLocalCollection('offline-incoming', records)) {
                renderIncoming(); showToast('Request imported for review', 'Sender identity remains unverified. No balance changed.', 'success');
            }
        } catch (error) { showToast('Could not import request', error.message || 'Choose a valid FlowPay request file.', 'error'); }
        event.currentTarget.value = '';
    });
    document.getElementById('offline-sync-now')?.addEventListener('click', syncQueue);
    document.getElementById('offline-refresh')?.addEventListener('click', refreshServer);
    serverList?.addEventListener('click', async event => {
        const button = event.target.closest('[data-offline-response]');
        if (!button) return;
        button.disabled = true;
        try {
            const response = await fetch('/api/offline/respond', { method: 'POST', credentials: 'same-origin', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ id: button.dataset.requestId, accepted: button.dataset.offlineResponse === 'accept' }) });
            const data = await response.json();
            if (!response.ok || !data.success) throw new Error(data.message || 'Could not update request.');
            showToast(data.status === 'simulated_success' ? 'Demo transfer recorded' : 'Request updated', data.message, data.status === 'simulated_success' ? 'success' : 'info');
            await refreshServer();
        } catch (error) { button.disabled = false; showToast('Could not update request', error.message || 'Try again when online.', 'error'); }
    });
    window.addEventListener('online', syncQueue);
    window.addEventListener('offline', setConnection);
    setConnection(); renderLocal(); refreshServer();
    if (navigator.onLine) syncQueue();
}

function updateSyncTimestamp() {
    const labels = document.querySelectorAll('.sync-caption');
    if (!labels.length || !navigator.onLine) return;
    const time = new Intl.DateTimeFormat(undefined, { hour: 'numeric', minute: '2-digit' }).format(new Date());
    labels.forEach(label => { label.dataset.loadedAt = time; });
}

function localStorageKey(collection) {
    let remembered = '';
    try { remembered = localStorage.getItem('flowpay:last-account-key') || ''; } catch (_) { /* Storage may be unavailable. */ }
    const account = document.body.dataset.accountKey || remembered || 'local-user';
    return `flowpay:${collection}:${encodeURIComponent(account)}`;
}

function paymentDraftKey() {
    return localStorageKey('payment-draft');
}

function readLocalCollection(collection) {
    try {
        const value = JSON.parse(localStorage.getItem(localStorageKey(collection)) || '[]');
        return Array.isArray(value) ? value : [];
    } catch (_) { return []; }
}

function writeLocalCollection(collection, records) {
    try {
        localStorage.setItem(localStorageKey(collection), JSON.stringify(records));
        return true;
    } catch (_) {
        showToast('Could not save on this device', 'Check your browser storage settings and available space.', 'error');
        return false;
    }
}

function makeLocalId() {
    if (window.crypto?.randomUUID) return window.crypto.randomUUID();
    return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, char => {
        const value = Math.floor(Math.random() * 16);
        return (char === 'x' ? value : (value & 0x3) | 0x8).toString(16);
    });
}

function initSavedContacts() {
    const render = () => {
        const contacts = readLocalCollection('saved-recipients').filter(contact => contact && typeof contact.name === 'string' && typeof contact.upi === 'string');
        const dashboardWrap = document.getElementById('saved-contacts');
        const dashboardList = document.getElementById('saved-contact-list');
        const payWrap = document.getElementById('payment-saved-contacts');
        const payList = document.getElementById('payment-saved-contact-list');
        if (dashboardList) dashboardList.replaceChildren();
        if (payList) payList.replaceChildren();
        dashboardWrap?.classList.toggle('hidden', contacts.length === 0);
        payWrap?.classList.toggle('hidden', contacts.length === 0);
        document.querySelectorAll('.save-recipient').forEach(button => {
            const saved = contacts.some(contact => contact.upi.toLowerCase() === button.dataset.upi.toLowerCase());
            button.setAttribute('aria-pressed', String(saved));
            button.innerHTML = `<i class="fa-${saved ? 'solid' : 'regular'} fa-star" aria-hidden="true"></i> ${saved ? 'Saved recipient' : 'Save recipient'}`;
        });
        contacts.forEach(contact => {
            if (dashboardList) {
                const link = document.createElement('a');
                link.className = 'saved-contact';
                link.href = `/pay?${new URLSearchParams({ receiver_name: contact.name, receiver_upi: contact.upi })}`;
                link.innerHTML = '<i class="fa-solid fa-paper-plane" aria-hidden="true"></i>';
                const label = document.createElement('span');
                label.textContent = `${contact.name} · ${contact.upi}`;
                link.append(label);
                dashboardList.append(link);
            }
            if (payList) {
                const button = document.createElement('button');
                button.type = 'button';
                button.className = 'saved-contact saved-contact-button';
                button.dataset.contactName = contact.name;
                button.dataset.contactUpi = contact.upi;
                button.innerHTML = '<i class="fa-solid fa-user-check" aria-hidden="true"></i>';
                const label = document.createElement('span');
                label.textContent = `${contact.name} · ${contact.upi}`;
                button.append(label);
                payList.append(button);
            }
        });
    };
    render();
    document.addEventListener('click', event => {
        const save = event.target.closest('.save-recipient');
        if (save) {
            const contacts = readLocalCollection('saved-recipients').filter(contact => contact && typeof contact.name === 'string' && typeof contact.upi === 'string');
            const index = contacts.findIndex(contact => contact.upi.toLowerCase() === save.dataset.upi.toLowerCase());
            if (index >= 0) {
                contacts.splice(index, 1);
                showToast('Recipient removed', 'This recipient is no longer saved on this device.', 'success');
            } else {
                contacts.unshift({ name: save.dataset.name, upi: save.dataset.upi });
                showToast('Recipient saved', 'Saved only in this browser profile.', 'success');
            }
            writeLocalCollection('saved-recipients', contacts.slice(0, 20));
            render();
        }
        const selected = event.target.closest('.saved-contact-button');
        if (selected) {
            document.getElementById('receiver-name').value = selected.dataset.contactName;
            document.getElementById('receiver-upi').value = selected.dataset.contactUpi;
            document.getElementById('receiver-name').focus();
            showToast('Recipient selected', 'Verify the UPI ID and amount before you pay.');
        }
    });
}

function initLocalMoneyTools() {
    const assistantForm = document.getElementById('assistant-form');
    assistantForm?.addEventListener('submit', event => {
        event.preventDefault();
        const question = document.getElementById('assistant-question').value.trim();
        const rows = [...document.querySelectorAll('#dashboard-transactions .filterable-transaction')];
        const settled = rows.filter(row => row.dataset.status === 'settled');
        const total = settled.reduce((sum, row) => sum + Number(row.dataset.amount || 0), 0);
        const answer = /spend|spent|paid|expense|month|total|money/i.test(question)
            ? `This page has ${rows.length} recent payment attempts. ${settled.length} are marked settled in FlowPay, totaling ${formatINR(total)}. The rest are not verified. This is only the latest loaded history and cannot confirm your actual monthly spending; check your bank statement.`
            : `I can summarize the ${rows.length} recent payment attempts loaded on this page. I can’t see bank balances, received money, or unverified spending. Try asking about recent payment attempts.`;
        document.getElementById('assistant-answer').textContent = answer;
    });

    const splitList = document.getElementById('split-list');
    const splitForm = document.getElementById('split-form');
    const renderSplits = () => {
        if (!splitList) return;
        splitList.replaceChildren();
        readLocalCollection('splits').forEach(split => {
            const card = document.createElement('article');
            card.className = 'local-record-card';
            const title = document.createElement('div');
            title.className = 'local-record-heading';
            const heading = document.createElement('strong');
            heading.textContent = split.title;
            const total = document.createElement('span');
            total.textContent = `${formatINR(split.total)} total`;
            title.append(heading, total);
            card.append(title);
            const list = document.createElement('div');
            list.className = 'share-list';
            split.people.forEach((person, index) => {
                const row = document.createElement('div');
                row.className = 'share-row';
                const detail = document.createElement('span');
                detail.textContent = `${person.name} · ${formatINR(person.share)}${person.repaid ? ' · repayment noted locally' : ' · owes'}`;
                const action = document.createElement('button');
                action.type = 'button';
                action.className = 'text-action';
                action.textContent = person.repaid ? 'Undo note' : 'Note repaid';
                action.dataset.splitId = split.id;
                action.dataset.personIndex = String(index);
                row.append(detail, action);
                list.append(row);
            });
            card.append(list);
            const share = document.createElement('button');
            share.type = 'button';
            share.className = 'text-action share-split';
            share.textContent = 'Share split';
            share.dataset.shareSplit = split.id;
            card.append(share);
            const remove = document.createElement('button');
            remove.type = 'button';
            remove.className = 'text-action local-delete';
            remove.textContent = 'Delete split';
            remove.dataset.collection = 'splits';
            remove.dataset.recordId = split.id;
            card.append(remove);
            splitList.append(card);
        });
    };
    splitForm?.addEventListener('submit', event => {
        event.preventDefault();
        const title = document.getElementById('split-title').value.trim();
        const total = Number(document.getElementById('split-total').value);
        const names = [...new Set(document.getElementById('split-people').value.split(',').map(name => name.trim()).filter(Boolean))];
        if (!Number.isFinite(total) || total <= 0 || names.length < 2 || names.length > 20) {
            showToast('Check the split details', 'Enter a positive total and 2–20 different participant names.', 'error');
            return;
        }
        const cents = Math.round(total * 100);
        const each = Math.floor(cents / names.length);
        const remainder = cents % names.length;
        const split = { id: makeLocalId(), title, total: cents / 100, createdAt: new Date().toISOString(), people: names.map((name, index) => ({ name, share: (each + (index < remainder ? 1 : 0)) / 100, repaid: false })) };
        const records = readLocalCollection('splits');
        records.unshift(split);
        if (writeLocalCollection('splits', records.slice(0, 50))) {
            splitForm.reset();
            renderSplits();
            showToast('Bill split saved', 'Shares are saved locally. Repayment notes are not bank-verified.', 'success');
        }
    });
    splitList?.addEventListener('click', event => {
        const share = event.target.closest('[data-share-split]');
        if (share) {
            const split = readLocalCollection('splits').find(record => record.id === share.dataset.shareSplit);
            if (!split) return;
            const details = split.people.map(person => `${person.name}: ${formatINR(person.share)}${person.repaid ? ' (repayment noted locally)' : ''}`).join('\n');
            const text = `${split.title} · ${formatINR(split.total)} total\n${details}\nFlowPay split note only; it does not confirm or send payments.`;
            if (navigator.share) navigator.share({ title: 'FlowPay bill split', text }).catch(() => {});
            else copyText(text, 'Split details copied');
            return;
        }
        const action = event.target.closest('[data-split-id]');
        if (action) {
            const records = readLocalCollection('splits');
            const split = records.find(record => record.id === action.dataset.splitId);
            const person = split?.people[Number(action.dataset.personIndex)];
            if (person) {
                person.repaid = !person.repaid;
                writeLocalCollection('splits', records);
                renderSplits();
            }
            return;
        }
        deleteLocalRecord(event.target.closest('.local-delete'), renderSplits);
    });
    renderSplits();

    const reminderList = document.getElementById('reminder-list');
    const reminderForm = document.getElementById('reminder-form');
    const renderReminders = () => {
        if (!reminderList) return;
        reminderList.replaceChildren();
        const records = readLocalCollection('reminders').map(reminder => ({ ...reminder, displayDate: getNextReminderDate(reminder) }))
            .sort((a, b) => a.displayDate.localeCompare(b.displayDate));
        records.forEach(reminder => {
            const card = document.createElement('article');
            card.className = 'local-record-card reminder-record';
            const content = document.createElement('div');
            content.className = 'local-record-heading';
            const detail = document.createElement('div');
            const name = document.createElement('strong');
            name.textContent = reminder.name;
            const info = document.createElement('span');
            info.textContent = `${reminder.amount > 0 ? `${formatINR(reminder.amount)} · ` : ''}${formatDate(reminder.displayDate)} · ${reminder.repeat === 'none' ? 'one time' : reminder.repeat}`;
            detail.append(name, info);
            const due = document.createElement('span');
            due.className = 'due-label';
            due.textContent = reminderDueLabel(reminder.displayDate);
            content.append(detail, due);
            card.append(content);
            const remove = document.createElement('button');
            remove.type = 'button';
            remove.className = 'text-action local-delete';
            remove.textContent = 'Delete reminder';
            remove.dataset.collection = 'reminders';
            remove.dataset.recordId = reminder.id;
            card.append(remove);
            reminderList.append(card);
        });
    };
    reminderForm?.addEventListener('submit', event => {
        event.preventDefault();
        const name = document.getElementById('reminder-name').value.trim();
        const amount = Number(document.getElementById('reminder-amount').value || 0);
        const date = document.getElementById('reminder-date').value;
        if (!name || !date || amount < 0) return;
        const records = readLocalCollection('reminders');
        records.push({ id: makeLocalId(), name, amount, date, repeat: document.getElementById('reminder-repeat').value });
        if (writeLocalCollection('reminders', records.slice(-100))) {
            reminderForm.reset();
            renderReminders();
            announceUpcomingReminders(records);
            showToast('Reminder saved', 'It will appear in FlowPay on this device. No payment is scheduled.', 'success');
        }
    });
    reminderList?.addEventListener('click', event => deleteLocalRecord(event.target.closest('.local-delete'), renderReminders));
    renderReminders();
    announceUpcomingReminders(readLocalCollection('reminders'));

    const goalList = document.getElementById('goal-list');
    const goalForm = document.getElementById('goal-form');
    const renderGoals = () => {
        if (!goalList) return;
        goalList.replaceChildren();
        readLocalCollection('goals').forEach(goal => {
            const card = document.createElement('article');
            card.className = 'local-record-card';
            const header = document.createElement('div');
            header.className = 'local-record-heading';
            const name = document.createElement('strong');
            name.textContent = goal.name;
            const amounts = document.createElement('span');
            amounts.textContent = `${formatINR(goal.saved)} of ${formatINR(goal.target)}`;
            header.append(name, amounts);
            card.append(header);
            const bar = document.createElement('div');
            bar.className = 'goal-progress';
            const fill = document.createElement('span');
            fill.style.width = `${Math.min(100, Math.max(0, goal.saved / goal.target * 100))}%`;
            bar.append(fill);
            card.append(bar);
            const left = Math.max(0, goal.target - goal.saved);
            const months = Math.max(1, Math.ceil((new Date(`${goal.date}T12:00:00`) - new Date()) / (30 * 86400000)));
            const target = document.createElement('p');
            target.className = 'field-hint';
            target.textContent = left === 0 ? 'Target amount reached based on your own entry.' : `${formatINR(left)} remaining · plan about ${formatINR(left / months)} each month until ${formatDate(goal.date)}.`;
            card.append(target);
            const updateRow = document.createElement('div');
            updateRow.className = 'inline-form goal-update';
            const contribution = document.createElement('input');
            contribution.type = 'number'; contribution.min = '0.01'; contribution.step = '0.01'; contribution.placeholder = 'Add saved amount'; contribution.className = 'form-control'; contribution.setAttribute('aria-label', `Add to ${goal.name} goal`);
            const add = document.createElement('button');
            add.type = 'button'; add.className = 'btn btn-secondary'; add.textContent = 'Update'; add.dataset.goalId = goal.id;
            updateRow.append(contribution, add);
            card.append(updateRow);
            const remove = document.createElement('button');
            remove.type = 'button'; remove.className = 'text-action local-delete'; remove.textContent = 'Delete goal'; remove.dataset.collection = 'goals'; remove.dataset.recordId = goal.id;
            card.append(remove);
            goalList.append(card);
        });
    };
    goalForm?.addEventListener('submit', event => {
        event.preventDefault();
        const target = Number(document.getElementById('goal-target').value);
        const saved = Number(document.getElementById('goal-saved').value);
        const date = document.getElementById('goal-date').value;
        const name = document.getElementById('goal-name').value.trim();
        if (!name || !date || target <= 0 || saved < 0) return;
        const records = readLocalCollection('goals');
        records.unshift({ id: makeLocalId(), name, target, saved, date });
        if (writeLocalCollection('goals', records.slice(0, 50))) {
            goalForm.reset();
            document.getElementById('goal-saved').value = '0';
            renderGoals();
            showToast('Savings goal created', 'This is a planning estimate, not a bank balance.', 'success');
        }
    });
    goalList?.addEventListener('click', event => {
        const update = event.target.closest('[data-goal-id]');
        if (update) {
            const input = update.parentElement.querySelector('input');
            const addition = Number(input.value);
            if (!Number.isFinite(addition) || addition <= 0) {
                showToast('Enter an amount', 'Use a positive amount to update your estimate.', 'error');
                return;
            }
            const goals = readLocalCollection('goals');
            const goal = goals.find(record => record.id === update.dataset.goalId);
            if (goal) {
                goal.saved = Math.round((goal.saved + addition) * 100) / 100;
                writeLocalCollection('goals', goals);
                renderGoals();
                showToast('Goal updated', 'Your estimated progress was saved on this device.', 'success');
            }
            return;
        }
        deleteLocalRecord(event.target.closest('.local-delete'), renderGoals);
    });
    renderGoals();

    document.getElementById('clear-local-tools')?.addEventListener('click', () => {
        if (!window.confirm('Clear saved recipients, bill splits, reminders, savings goals, and this-tab draft from this browser?')) return;
        try {
            ['saved-recipients', 'splits', 'reminders', 'goals'].forEach(key => localStorage.removeItem(localStorageKey(key)));
            sessionStorage.removeItem(paymentDraftKey());
            window.location.reload();
        } catch (_) {
            showToast('Could not clear local data', 'This browser is blocking access to its local storage.', 'error');
        }
    });
}

function deleteLocalRecord(button, render) {
    if (!button) return;
    const records = readLocalCollection(button.dataset.collection).filter(record => record.id !== button.dataset.recordId);
    if (writeLocalCollection(button.dataset.collection, records)) render();
}

function formatINR(amount) {
    return new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 2 }).format(Number(amount) || 0);
}

function formatDate(date) {
    const parsed = new Date(`${date}T12:00:00`);
    return Number.isNaN(parsed.getTime()) ? date : new Intl.DateTimeFormat(undefined, { day: 'numeric', month: 'short', year: 'numeric' }).format(parsed);
}

function getNextReminderDate(reminder) {
    let date = new Date(`${reminder.date}T12:00:00`);
    const today = new Date(); today.setHours(0, 0, 0, 0);
    if (reminder.repeat === 'monthly') {
        while (date < today) {
            const day = date.getDate(); date.setDate(1); date.setMonth(date.getMonth() + 1);
            date.setDate(Math.min(day, new Date(date.getFullYear(), date.getMonth() + 1, 0).getDate()));
        }
    } else if (reminder.repeat === 'yearly') {
        while (date < today) date.setFullYear(date.getFullYear() + 1);
    }
    return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`;
}

function reminderDueLabel(date) {
    const due = new Date(`${date}T00:00:00`); const today = new Date(); today.setHours(0, 0, 0, 0);
    const days = Math.round((due - today) / 86400000);
    return days < 0 ? 'Overdue' : days === 0 ? 'Due today' : days <= 3 ? `Due in ${days} days` : 'Upcoming';
}

function announceUpcomingReminders(records) {
    const due = records.map(record => ({ record, date: getNextReminderDate(record) }))
        .filter(item => ['Overdue', 'Due today', 'Due in 1 days', 'Due in 2 days', 'Due in 3 days'].includes(reminderDueLabel(item.date)));
    if (due.length) showToast('Upcoming payment reminder', `${due.length} bill or subscription reminder${due.length === 1 ? '' : 's'} are due soon. Review them in Money tools.`);
}

function initPrintReport() {
    document.getElementById('print-history')?.addEventListener('click', () => window.print());
}

function initDashboardSearch() {
    document.querySelectorAll('[data-notice]').forEach(button => button.addEventListener('click', () => {
        showToast('Request money', button.dataset.notice);
    }));
    const input = document.getElementById('dashboard-search');
    const list = document.getElementById('dashboard-transactions');
    if (!input || !list) return;
    const rows = [...list.querySelectorAll('.filterable-transaction')];
    const empty = document.getElementById('dashboard-empty-filter');
    input.addEventListener('input', () => {
        const query = input.value.trim().toLowerCase();
        let visible = 0;
        rows.forEach(row => {
            const match = row.dataset.search.toLowerCase().includes(query);
            row.classList.toggle('hidden', !match);
            if (match) visible++;
        });
        empty?.classList.toggle('hidden', visible !== 0 || rows.length === 0);
    });
    list.addEventListener('click', event => {
        const link = event.target.closest('.pay-again-link');
        if (!link) return;
        event.preventDefault();
        const params = new URLSearchParams({ receiver_name: link.dataset.recipientName, receiver_upi: link.dataset.recipientUpi });
        window.location.href = `${link.href}?${params.toString()}`;
    });
}

function initHistoryTools() {
    const list = document.getElementById('history-transactions');
    if (!list) return;
    const rows = [...list.querySelectorAll('.history-transaction')];
    const controls = ['history-search', 'history-status', 'history-from', 'history-to', 'history-min', 'history-max']
        .map(id => document.getElementById(id)).filter(Boolean);
    const count = document.getElementById('history-count');
    const empty = document.getElementById('history-no-results');
    const filter = () => {
        const query = document.getElementById('history-search').value.trim().toLowerCase();
        const status = document.getElementById('history-status').value;
        const from = document.getElementById('history-from').value;
        const to = document.getElementById('history-to').value;
        const minText = document.getElementById('history-min').value;
        const maxText = document.getElementById('history-max').value;
        let visible = 0;
        let pending = 0;
        let settledTotal = 0;
        rows.forEach(row => {
            const amount = Number(row.dataset.amount);
            const match = row.dataset.search.toLowerCase().includes(query)
                && (status === 'all' || row.dataset.status === status)
                && (!from || row.dataset.date >= from)
                && (!to || row.dataset.date <= to)
                && (!minText || amount >= Number(minText))
                && (!maxText || amount <= Number(maxText));
            row.classList.toggle('hidden', !match);
            if (match) {
                visible++;
                if (row.dataset.status === 'initiated') pending++;
                if (row.dataset.status === 'settled') settledTotal += amount;
            }
        });
        if (count) count.textContent = `${visible} of ${rows.length} loaded attempts`;
        document.getElementById('summary-attempts').textContent = String(visible);
        document.getElementById('summary-pending').textContent = String(pending);
        document.getElementById('summary-settled').textContent = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' }).format(settledTotal);
        empty?.classList.toggle('hidden', visible !== 0 || rows.length === 0);
    };
    controls.forEach(control => control.addEventListener(control.type === 'search' ? 'input' : 'change', filter));
    document.getElementById('clear-history-filters')?.addEventListener('click', () => {
        controls.forEach(control => { control.value = control.id === 'history-status' ? 'all' : ''; });
        filter();
    });
    document.getElementById('export-history')?.addEventListener('click', () => exportHistory(rows));
    list.addEventListener('click', async event => {
        const copy = event.target.closest('.copy-reference');
        if (copy) {
            await copyText(copy.dataset.reference, 'Reference copied');
            return;
        }
        const report = event.target.closest('.report-payment');
        if (report) showToast('Payment help', `Check your bank or UPI app first. Share reference ${report.dataset.reference} with its support team. FlowPay cannot confirm settlement.`);
    });
    filter();
}

function csvSafe(value) {
    const text = String(value ?? '');
    const safe = /^[=+\-@]/.test(text) ? `'${text}` : text;
    return `"${safe.replaceAll('"', '""')}"`;
}

function exportHistory(rows) {
    const visible = rows.filter(row => !row.classList.contains('hidden'));
    if (!visible.length) {
        showToast('Nothing to export', 'Adjust the filters to include payment attempts.', 'error');
        return;
    }
    const table = [['Recipient', 'UPI ID', 'Amount INR', 'Status', 'Date', 'FlowPay reference']];
    visible.forEach(row => {
        table.push([
            row.querySelector('.tx-title')?.textContent.trim(),
            row.querySelector('.tx-upi')?.textContent.trim(),
            row.dataset.amount,
            row.dataset.status === 'initiated' ? 'Not verified' : row.dataset.status,
            row.dataset.date,
            row.dataset.reference
        ]);
    });
    const csv = '\uFEFF' + table.map(record => record.map(csvSafe).join(',')).join('\r\n');
    const url = URL.createObjectURL(new Blob([csv], { type: 'text/csv;charset=utf-8' }));
    const link = document.createElement('a');
    link.href = url;
    link.download = `flowpay-attempts-${new Date().toISOString().slice(0, 10)}.csv`;
    link.click();
    URL.revokeObjectURL(url);
    showToast('CSV downloaded', `${visible.length} filtered payment attempts exported.`, 'success');
}

function initLegacyPaymentForm() {
    const form = document.getElementById('payment-form');
    if (!form) return;
    const confirmation = document.getElementById('payment-confirmation');
    const resultPanel = document.getElementById('payment-result');
    form.addEventListener('submit', event => {
        event.preventDefault();
        const upi = document.getElementById('receiver-upi').value.trim();
        if (!/^[A-Za-z0-9._-]{2,}@[A-Za-z0-9.-]{2,}$/.test(upi)) {
            document.getElementById('receiver-upi').setCustomValidity('Enter a valid UPI ID, for example name@bank.');
            document.getElementById('receiver-upi').reportValidity();
            document.getElementById('receiver-upi').setCustomValidity('');
            return;
        }
        const amount = Number(document.getElementById('pay-amount').value);
        if (!Number.isFinite(amount) || amount <= 0) return;
        document.getElementById('confirm-name').textContent = document.getElementById('receiver-name').value.trim();
        document.getElementById('confirm-upi').textContent = upi;
        document.getElementById('confirm-amount').textContent = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' }).format(amount);
        const note = document.getElementById('payment-note').value.trim();
        document.getElementById('confirm-note').textContent = note;
        document.getElementById('confirm-note-row').classList.toggle('hidden', !note);
        form.classList.add('hidden');
        confirmation.classList.remove('hidden');
        resultPanel.classList.add('hidden');
        confirmation.scrollIntoView({ behavior: 'smooth', block: 'center' });
    });
    document.getElementById('edit-payment').addEventListener('click', () => {
        confirmation.classList.add('hidden');
        form.classList.remove('hidden');
        document.getElementById('receiver-name').focus();
    });
    document.getElementById('confirm-payment').addEventListener('click', submitPayment);
    document.getElementById('payment-returned').addEventListener('click', () => {
        document.getElementById('returned-message').classList.remove('hidden');
        showToast('Check your UPI app', 'FlowPay has not received verified payment confirmation.', 'info');
    });
    document.getElementById('save-payment-draft').addEventListener('click', saveDraft);
    document.getElementById('restore-payment-draft').addEventListener('click', restoreDraft);
    document.getElementById('clear-payment-draft').addEventListener('click', clearDraft);
    const noteInput = document.getElementById('payment-note');
    const amountInput = document.getElementById('pay-amount');
    const riskDetail = document.getElementById('scam-risk-detail');
    const updateRiskHint = () => {
        const pressurePattern = /\b(urgent|refund|prize|lottery|kyc|verification|verify|investment|fee|reward|job offer)\b/i;
        const noteLooksPressured = pressurePattern.test(noteInput.value);
        const highValue = Number(amountInput.value) >= 50000;
        riskDetail.textContent = noteLooksPressured
            ? 'This note includes wording sometimes used to pressure people into payments. Verify the request independently; this is only a risk indicator, not proof of fraud.'
            : highValue ? 'This is a high-value transfer. Double-check the recipient and amount in your UPI app.' : '';
        riskDetail.classList.toggle('hidden', !noteLooksPressured && !highValue);
    };
    noteInput.addEventListener('input', updateRiskHint);
    amountInput.addEventListener('input', updateRiskHint);
    try {
        if (sessionStorage.getItem(paymentDraftKey())) {
            document.getElementById('restore-payment-draft').classList.remove('hidden');
            document.getElementById('clear-payment-draft').classList.remove('hidden');
        }
    } catch (_) { /* Drafts are optional if browser storage is disabled. */ }
    const params = new URLSearchParams(window.location.search);
    if (params.has('receiver_upi')) {
        document.getElementById('receiver-upi').value = params.get('receiver_upi');
        document.getElementById('receiver-name').value = params.get('receiver_name') || '';
        document.getElementById('receiver-name').focus();
    }
    initQrScanner();
}

async function submitPaymentLegacy() {
    const button = document.getElementById('confirm-payment');
    button.disabled = true;
    try {
        const response = await fetch('/api/pay', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({
                receiver_name: document.getElementById('receiver-name').value.trim(),
                receiver_upi: document.getElementById('receiver-upi').value.trim(),
                amount: document.getElementById('pay-amount').value
            })
        });
        const result = await response.json();
        if (!response.ok || !result.success) throw new Error(result.message || 'Could not create the payment request.');
        const note = document.getElementById('payment-note').value.trim();
        const intent = replaceIntentNote(result.upi_url, note || 'FlowPay UPI payment');
        document.getElementById('payment-message').textContent = result.message;
        document.getElementById('upi-open-link').href = intent;
        const reference = intent.match(/[?&]tr=([^&]+)/)?.[1] || '';
        document.getElementById('payment-reference').textContent = decodeURIComponent(reference.replaceAll('+', ' '));
        document.getElementById('payment-confirmation').classList.add('hidden');
        document.getElementById('payment-result').classList.remove('hidden');
        document.getElementById('payment-result').scrollIntoView({ behavior: 'smooth', block: 'center' });
    } catch (error) {
        showToast('Payment not started', error.message || 'Unable to contact FlowPay.', 'error');
    } finally {
        button.disabled = false;
    }
}

function replaceIntentNote(intent, note) {
    const [base, query = ''] = intent.split('?');
    const params = new URLSearchParams(query);
    params.set('tn', note.slice(0, 80));
    return `${base}?${params.toString()}`;
}

function saveDraft() {
    const draft = {
        name: document.getElementById('receiver-name').value.trim(),
        upi: document.getElementById('receiver-upi').value.trim(),
        amount: document.getElementById('pay-amount').value,
        note: document.getElementById('payment-note').value.trim()
    };
    if (!draft.name && !draft.upi && !draft.amount && !draft.note) {
        showToast('Nothing to save', 'Enter payment details before saving a draft.', 'error');
        return;
    }
    try {
        sessionStorage.setItem(paymentDraftKey(), JSON.stringify(draft));
        document.getElementById('restore-payment-draft').classList.remove('hidden');
        document.getElementById('clear-payment-draft').classList.remove('hidden');
        showToast('Draft saved on this tab', 'It is not a payment and will never be sent automatically.', 'success');
    } catch (_) {
        showToast('Draft not saved', 'This browser does not allow local draft storage.', 'error');
    }
}

function restoreDraft() {
    try {
        const draft = JSON.parse(sessionStorage.getItem(paymentDraftKey()) || '{}');
        document.getElementById('receiver-name').value = draft.name || '';
        document.getElementById('receiver-upi').value = draft.upi || '';
        document.getElementById('pay-amount').value = draft.amount || '';
        document.getElementById('payment-note').value = draft.note || '';
        showToast('Draft restored', 'Review every detail before continuing to your UPI app.', 'success');
    } catch (_) {
        showToast('Draft unavailable', 'This tab could not restore the saved details.', 'error');
    }
}

function clearDraft() {
    try { sessionStorage.removeItem(paymentDraftKey()); } catch (_) { /* No action needed. */ }
    document.getElementById('restore-payment-draft').classList.add('hidden');
    document.getElementById('clear-payment-draft').classList.add('hidden');
    showToast('Draft cleared', 'No payment was sent.', 'success');
}

function initQrScanner() {
    const openButton = document.getElementById('open-qr-scanner');
    if (!openButton) return;
    const panel = document.getElementById('qr-scanner');
    const video = document.getElementById('qr-video');
    const message = document.getElementById('scan-message');
    const closeScanner = () => {
        qrScanActive = false;
        qrStream?.getTracks().forEach(track => track.stop());
        qrStream = null;
        video.srcObject = null;
        panel.classList.add('hidden');
    };
    window.onFlowPayQrScanned = (raw) => {
        const parsed = parseUpiQr(raw || '');
        if (parsed) {
            document.getElementById('receiver-upi').value = parsed.upi;
            document.getElementById('receiver-upi').dispatchEvent(new Event('change'));
            document.getElementById('receiver-name').value = parsed.name || parsed.upi.split('@')[0];
            if (parsed.amount) document.getElementById('pay-amount').value = parsed.amount;
            if (parsed.note) document.getElementById('payment-note').value = parsed.note;
            closeScanner();
            showToast('QR Scanned', 'Verified recipient details loaded.', 'success');
        } else {
            showToast('Invalid QR', 'Could not read a valid UPI / FlowPay QR.', 'error');
        }
    };
    openButton.addEventListener('click', async () => {
        if (window.FlowPayAndroid && typeof window.FlowPayAndroid.openNativeQrScanner === 'function') {
            window.FlowPayAndroid.openNativeQrScanner();
            return;
        }
        panel.classList.remove('hidden');
        panel.scrollIntoView({ behavior: 'smooth', block: 'center' });
        if (!navigator.mediaDevices?.getUserMedia) {
            message.textContent = 'Opening mobile camera for QR scan…';
            document.getElementById('qr-file-input')?.click();
            return;
        }
        try {
            qrStream = await navigator.mediaDevices.getUserMedia({ video: { facingMode: { ideal: 'environment' } }, audio: false });
            video.srcObject = qrStream;
            await video.play();
            qrScanActive = true;
            message.textContent = 'Camera active! Point at a FlowPay or UPI QR code.';
            const detector = ('BarcodeDetector' in window) ? new BarcodeDetector({ formats: ['qr_code'] }) : null;
            scanFrame(detector, video, message, closeScanner);
        } catch (err) {
            message.textContent = 'Camera permission denied or unavailable (' + (err?.name || 'Error') + '). Use "Scan QR from Photo / Mobile Camera" below.';
        }
    });

    const fileInput = document.getElementById('qr-file-input');
    if (fileInput) {
        fileInput.addEventListener('change', async (e) => {
            const file = e.target.files?.[0];
            if (!file) return;
            const img = new Image();
            img.onload = async () => {
                let raw = '';
                if ('BarcodeDetector' in window) {
                    try {
                        const det = new BarcodeDetector({ formats: ['qr_code'] });
                        const codes = await det.detect(img);
                        if (codes.length) raw = codes[0].rawValue || '';
                    } catch (_) {}
                }
                if (!raw && typeof window.jsQR === 'function') {
                    const canvas = document.createElement('canvas');
                    canvas.width = img.width;
                    canvas.height = img.height;
                    const ctx = canvas.getContext('2d');
                    ctx.drawImage(img, 0, 0);
                    const imgData = ctx.getImageData(0, 0, canvas.width, canvas.height);
                    const code = window.jsQR(imgData.data, canvas.width, canvas.height);
                    if (code) raw = code.data || '';
                }
                const parsed = parseUpiQr(raw);
                if (parsed) {
                    document.getElementById('receiver-upi').value = parsed.upi;
                    document.getElementById('receiver-upi').dispatchEvent(new Event('change'));
                    document.getElementById('receiver-name').value = parsed.name || parsed.upi.split('@')[0];
                    if (parsed.amount) document.getElementById('pay-amount').value = parsed.amount;
                    closeScanner();
                    showToast('QR Scanned', 'Verified recipient loaded.', 'success');
                } else {
                    showToast('QR Not Found', 'Could not detect a valid FlowPay/UPI QR in that image.', 'error');
                }
            };
            img.src = URL.createObjectURL(file);
        });
    }

    document.getElementById('close-qr-scanner').addEventListener('click', closeScanner);
    document.getElementById('stop-qr-scanner').addEventListener('click', closeScanner);
    if (window.location.hash === '#open-qr-scanner') window.setTimeout(() => openButton.click(), 120);
}

async function scanFrame(detector, video, message, closeScanner) {
    if (!qrScanActive) return;
    try {
        let raw = '';
        if (detector) {
            const codes = await detector.detect(video);
            if (codes.length) raw = codes[0].rawValue || '';
        } else if (typeof window.jsQR === 'function' && video.readyState >= 2 && video.videoWidth > 0) {
            const canvas = document.createElement('canvas');
            canvas.width = video.videoWidth;
            canvas.height = video.videoHeight;
            const ctx = canvas.getContext('2d');
            ctx.drawImage(video, 0, 0, canvas.width, canvas.height);
            const imgData = ctx.getImageData(0, 0, canvas.width, canvas.height);
            const code = window.jsQR(imgData.data, canvas.width, canvas.height);
            if (code) raw = code.data || '';
        }
        if (raw) {
            const parsed = parseUpiQr(raw);
            if (parsed) {
                document.getElementById('receiver-upi').value = parsed.upi;
                document.getElementById('receiver-upi').dispatchEvent(new Event('change'));
                document.getElementById('receiver-name').value = parsed.name || parsed.upi.split('@')[0];
                if (parsed.amount) document.getElementById('pay-amount').value = parsed.amount;
                if (parsed.note) document.getElementById('payment-note').value = parsed.note;
                closeScanner();
                showToast('Details added', 'Check the recipient and amount before you pay.', 'success');
                return;
            }
            message.textContent = 'This QR can’t be used for payment here. Try a UPI QR or enter the UPI ID.';
        }
    } catch (_) {
        message.textContent = 'Couldn’t read the QR. Adjust the camera and try again.';
    }
    window.setTimeout(() => scanFrame(detector, video, message, closeScanner), 300);
}

function parseUpiQr(value) {
    if (/^[A-Za-z0-9._-]{2,}@[A-Za-z0-9.-]{2,}$/.test(value.trim())) return { upi: value.trim() };
    if (!/^upi:\/\/pay\?/i.test(value)) return null;
    try {
        const query = value.slice(value.indexOf('?') + 1);
        const params = new URLSearchParams(query);
        const upi = params.get('pa') || '';
        if (!/^[A-Za-z0-9._-]{2,}@[A-Za-z0-9.-]{2,}$/.test(upi)) return null;
        const amount = params.get('am') || '';
        return {
            upi,
            name: params.get('pn') || '',
            amount: amount && Number(amount) > 0 ? amount : '',
            note: params.get('tn') || ''
        };
    } catch (_) { return null; }
}

function initReceivingTools() {
    document.querySelectorAll('.copy-upi').forEach(button => button.addEventListener('click', () => copyText(button.dataset.upi, 'UPI ID copied')));
    document.getElementById('share-upi')?.addEventListener('click', async event => {
        const upi = event.currentTarget.dataset.upi;
        try {
            if (navigator.share) await navigator.share({ title: 'My UPI ID', text: `Pay me on UPI: ${upi}` });
            else await copyText(upi, 'UPI ID copied');
        } catch (error) {
            if (error.name !== 'AbortError') showToast('Could not share', 'Copy your UPI ID and share it from your UPI app.', 'error');
        }
    });
}

async function copyText(value, successMessage) {
    try {
        await navigator.clipboard.writeText(value);
        showToast(successMessage, value, 'success');
    } catch (_) {
        showToast('Copy unavailable', 'Select and copy the reference manually.', 'error');
    }
}

// The payment page uses one short, reviewed form and leaves authorization to the user's UPI app.
function initPaymentForm() {
    const form = document.getElementById('payment-form');
    if (!form) return;
    const params = new URLSearchParams(window.location.search);
    const paramUpi = params.get('pa');
    const paramName = params.get('pn');
    const paramAmt = params.get('am');
    if (paramUpi) document.getElementById('receiver-upi').value = paramUpi;
    if (paramName) document.getElementById('receiver-name').value = paramName;
    if (paramAmt) document.getElementById('pay-amount').value = paramAmt;
    form.addEventListener('submit', event => {
        event.preventDefault();
        const upiInput = document.getElementById('receiver-upi');
        const upi = upiInput.value.trim();
        if (!/^[A-Za-z0-9._-]{2,}@[A-Za-z0-9.-]{2,}$/.test(upi)) {
            upiInput.setCustomValidity('Enter a valid UPI ID.');
            upiInput.reportValidity();
            upiInput.setCustomValidity('');
            return;
        }
        if (!document.getElementById('receiver-name').value.trim()) {
            document.getElementById('receiver-name').value = upi.split('@')[0];
        }
        submitPayment();
    });
    const params = new URLSearchParams(window.location.search);
    if (params.has('receiver_upi')) {
        document.getElementById('receiver-upi').value = params.get('receiver_upi');
        document.getElementById('receiver-name').value = params.get('receiver_name') || params.get('receiver_upi').split('@')[0];
    }
    initQrScanner();
}

function initPaymentModeStatus() {
    const card = document.getElementById('payment-mode-status');
    if (!card) return;
    const title = document.getElementById('payment-mode-title');
    const message = document.getElementById('payment-mode-message');
    const button = document.getElementById('payment-submit');
    const update = () => {
        const online = navigator.onLine;
        card.classList.toggle('is-online', online);
        card.classList.toggle('is-offline', !online);
        title.textContent = online ? 'Payment mode: Online UPI' : 'Payment mode: Offline unavailable';
        message.textContent = online
            ? 'Authorize this payment in your UPI app. FlowPay will not ask for your UPI PIN.'
            : 'Internet is required for this payment. Please try again when connected.';
        if (button) button.innerHTML = online
            ? '<i class="fa-solid fa-arrow-right"></i> Continue with UPI'
            : '<i class="fa-solid fa-wifi"></i> Internet required';
    };
    window.addEventListener('online', update);
    window.addEventListener('offline', update);
    update();
}

async function submitPayment() {
    const button = document.getElementById('payment-submit');
    const loader = document.getElementById('payment-loading');
    if (!navigator.onLine) {
        showToast('No internet connection', 'Internet is required for this payment. Please try again when connected.', 'error');
        return;
    }
    button.disabled = true;
    loader?.classList.remove('hidden');
    try {
        const response = await fetch('/api/pay', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({
                receiver_name: document.getElementById('receiver-name').value.trim(),
                receiver_upi: document.getElementById('receiver-upi').value.trim(),
                amount: document.getElementById('pay-amount').value
            })
        });
        const result = await response.json();
        if (!response.ok || !result.success) throw new Error('Payment could not be completed. Please try again.');
        const intent = replaceIntentNote(result.upi_url, 'FlowPay UPI payment');
        document.getElementById('payment-message').textContent = 'Review the recipient and amount in your UPI app, then authorize there to complete payment.';
        document.getElementById('upi-open-link').href = intent;
        const reference = intent.match(/[?&]tr=([^&]+)/)?.[1] || '';
        document.getElementById('payment-reference').textContent = decodeURIComponent(reference.replaceAll('+', ' '));
        document.getElementById('payment-form').classList.add('hidden');
        document.getElementById('payment-result').classList.remove('hidden');
        document.getElementById('payment-result').scrollIntoView({ behavior: 'smooth', block: 'center' });
    } catch (_) {
        showToast('Payment could not be completed', 'Please try again.', 'error');
    } finally {
        loader?.classList.add('hidden');
        button.disabled = false;
    }
}

function initServiceActions() {
    const note = document.getElementById('service-note');
    const panel = document.getElementById('bill-pay-panel');
    if (!note) return;
    document.querySelectorAll('.service-action[data-service], #more-services').forEach(button => {
        if (button.dataset.wired) return;
        button.dataset.wired = '1';
        button.addEventListener('click', () => {
        const service = button.dataset.service || 'Utility & Bill Payment';
        note.textContent = `Paying for ${service} (Demo Balance · Simulated).`;
        if (!panel) return;
        panel.classList.remove('hidden');
        panel.innerHTML = `
            <h3>${service}</h3>
            <div class="mt-2">
                <input id="bill-consumer-id" class="form-control mb-2" placeholder="Mobile / Consumer / Account Number">
                <input id="bill-amount" type="number" min="1" max="50000" step="0.01" class="form-control mb-2" placeholder="Amount (₹)">
                <button type="button" id="bill-pay-submit" class="btn btn-primary w-100"><i class="fa-solid fa-bolt"></i> Pay ${service} (Demo)</button>
            </div>`;
        panel.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
        document.getElementById('bill-pay-submit')?.addEventListener('click', async () => {
            const consumerId = document.getElementById('bill-consumer-id').value.trim();
            const amount = document.getElementById('bill-amount').value.trim();
            if (!consumerId || !amount || Number(amount) <= 0) {
                showToast('Invalid Bill Details', 'Enter consumer/mobile number and a valid amount.', 'error');
                return;
            }
            try {
                const res = await fetch('/api/bills/pay', {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify({ biller: service, consumer_id: consumerId, amount })
                });
                const data = await res.json();
                if (!res.ok || !data.success) {
                    showToast('Bill Payment Failed', data.message || 'Could not process bill.', 'error');
                    return;
                }
                showToast('Demo Bill Paid', data.message, 'success');
                note.textContent = data.message;
                panel.classList.add('hidden');
                loadDemoWalletAndIncoming();
            } catch (_) {
                showToast('Offline', 'Connect to internet to sync demo bill payment.', 'error');
            }
        });
        });
    });
}

async function saveProfile(event) {
    event.preventDefault();
    try {
        const response = await fetch('/api/profile', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({
                full_name: document.getElementById('prof-name').value.trim(),
                upi_id: document.getElementById('prof-upi').value.trim(),
                bank_name: document.getElementById('prof-bank')?.value || ''
            })
        });
        const result = await response.json();
        if (!response.ok || !result.success) throw new Error(result.message || 'Unable to save profile.');
        showToast('Profile saved', result.message, 'success');
    } catch (error) {
        showToast('Profile not saved', error.message || 'Unable to contact FlowPay.', 'error');
    }
}

function showToast(title, message, type = 'info') {
    const banner = document.getElementById('toast-banner');
    if (!banner) return;
    document.getElementById('toast-title').textContent = title;
    document.getElementById('toast-msg').textContent = message;
    const icon = document.getElementById('toast-icon');
    icon.className = type === 'error' ? 'fa-solid fa-circle-xmark text-danger' :
        type === 'success' ? 'fa-solid fa-circle-check text-success' : 'fa-solid fa-circle-info text-info';
    banner.classList.remove('hidden');
}

function closeToast() {
    document.getElementById('toast-banner')?.classList.add('hidden');
}

function initFlowPayV2Modules() {
    initLanguageAssistant();
    initOfflineProviderBanner();
    initDemoWalletAndIncoming();
    initVoiceToPay();
    initMerchantDashboard();
    initSupportSecurityModules();
}

function initLanguageAssistant() {
    const selector = document.getElementById('language-selector');
    if (!selector) return;
    const saved = localStorage.getItem('flowpay:lang') || 'en';
    selector.value = saved;
    const applyLang = async (lang) => {
        try {
            const res = await fetch(`/api/i18n/${encodeURIComponent(lang)}`);
            const data = await res.json();
            if (!data.success) return;
            document.querySelectorAll('[data-i18n]').forEach(el => {
                const key = el.getAttribute('data-i18n');
                if (data.strings[key]) el.textContent = data.strings[key];
            });
            localStorage.setItem('flowpay:lang', lang);
        } catch (_) { /* Keep current language when offline. */ }
    };
    if (saved !== 'en') applyLang(saved);
    selector.addEventListener('change', () => applyLang(selector.value));
}

async function initOfflineProviderBanner() {
    const modeTitle = document.getElementById('home-mode-title');
    const modeSub = document.getElementById('home-mode-subtitle');
    const tapSub = document.getElementById('tap-status-sub');
    const merchantTitle = document.getElementById('merchant-mode-title');
    let providerAvailable = false;
    try {
        if (navigator.onLine) {
            const res = await fetch('/api/offline/status');
            const data = await res.json();
            providerAvailable = Boolean(data.available);
        }
    } catch (_) { providerAvailable = false; }

    const updateModeUI = () => {
        if (modeTitle) {
            modeTitle.textContent = navigator.onLine
                ? 'Payment Mode: Online UPI'
                : (providerAvailable ? 'Payment Mode: Offline NFC Payment' : 'Offline Payment Unavailable');
        }
        if (modeSub && !navigator.onLine && !providerAvailable) {
            modeSub.textContent = 'No authorized offline payment integration (UPI Lite X / PSP) is provisioned.';
        }
        if (tapSub) {
            tapSub.textContent = providerAvailable ? 'NFC contactless ready' : 'Offline Payment Unavailable';
        }
        if (merchantTitle) {
            merchantTitle.textContent = providerAvailable ? 'Offline NFC Acceptance Active' : 'Offline Payment Unavailable';
        }
    };
    window.addEventListener('online', updateModeUI);
    window.addEventListener('offline', updateModeUI);
    updateModeUI();
}

function initTapToPay() {
    const btn = document.getElementById('home-tap-to-pay');
    const panel = document.getElementById('smart-tool-panel');
    if (!btn || !panel || btn.dataset.wired) return;
    btn.dataset.wired = '1';
    btn.addEventListener('click', () => {
        panel.classList.remove('hidden');
        const hasNfc = 'NDEFReader' in window;
        panel.innerHTML = `
            <h3><i class="fa-solid fa-wifi"></i> Tap to Pay · Offline &amp; NFC Demo</h3>
            <p class="text-secondary mt-1">Send <strong>Demo Balance (Simulated)</strong> to another FlowPay account. ${hasNfc ? 'Web NFC is supported on this browser.' : 'Using offline queue + sync fallback for this browser.'}</p>
            <div class="mt-2">
                <input id="tap-rec-name" class="form-control mb-2" placeholder="Recipient Name (e.g. Rahul)">
                <input id="tap-rec-upi" class="form-control mb-2" placeholder="Recipient FlowPay UPI ID (e.g. rahul@flowpay)">
                <input id="tap-amount" type="number" min="1" max="5000" step="0.01" class="form-control mb-2" placeholder="Demo Amount (₹)">
                <button type="button" id="tap-send-demo-btn" class="btn btn-primary w-100"><i class="fa-solid fa-paper-plane"></i> ${hasNfc ? 'Tap NFC / Send Offline Demo' : 'Send Offline Demo Request'}</button>
            </div>
            <div id="tap-result-box" class="reference-line hidden mt-2"></div>`;

        document.getElementById('tap-send-demo-btn')?.addEventListener('click', async () => {
            const name = document.getElementById('tap-rec-name').value.trim();
            const upi = document.getElementById('tap-rec-upi').value.trim();
            const amount = document.getElementById('tap-amount').value.trim();
            const box = document.getElementById('tap-result-box');
            if (!name || !/^[A-Za-z0-9._-]{2,}@[A-Za-z0-9.-]{2,}$/.test(upi) || !amount || Number(amount) <= 0) {
                showToast('Invalid Details', 'Enter recipient name, valid UPI ID, and positive amount.', 'error');
                return;
            }
            const reqId = (crypto.randomUUID ? crypto.randomUUID() : 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, c => {
                const r = Math.random() * 16 | 0; return (c === 'x' ? r : (r & 0x3 | 0x8)).toString(16);
            }));
            const payload = {
                id: reqId,
                recipient_name: name,
                recipient_upi: upi,
                amount: Number(amount).toFixed(2),
                note: 'NFC/Offline Demo Transfer',
                created_offline_at: new Date().toISOString()
            };

            // Try Web NFC write if available on Android Chrome
            if ('NDEFReader' in window) {
                try {
                    const ndef = new NDEFReader();
                    await ndef.write({ records: [{ recordType: 'url', data: `flowpay://offline-demo?id=${reqId}&pa=${encodeURIComponent(upi)}&pn=${encodeURIComponent(name)}&am=${payload.amount}` }] });
                    showToast('NFC Tag Written', 'Tap completed via Web NFC.', 'success');
                } catch (_) { /* Continue with offline queue + Supabase sync */ }
            }

            // Save to local offline queue and sync immediately if online
            try {
                const queueKey = 'flowpay:offline-requests:' + (document.body.dataset.accountKey || 'local-user');
                const existing = JSON.parse(localStorage.getItem(queueKey) || '[]');
                existing.unshift(payload);
                localStorage.setItem(queueKey, JSON.stringify(existing.slice(0, 50)));
            } catch (_) {}

            if (navigator.onLine) {
                try {
                    const res = await fetch('/api/offline/sync', {
                        method: 'POST',
                        headers: { 'Content-Type': 'application/json' },
                        body: JSON.stringify(payload)
                    });
                    const data = await res.json();
                    box.classList.remove('hidden');
                    box.innerHTML = data.success
                        ? `<strong>Offline Demo Request Sent!</strong><br>Ref: <code>${reqId}</code><br>Ask <strong>${upi}</strong> to open FlowPay and click <strong>Accept</strong>.`
                        : `<strong>Sync Error:</strong> ${data.message}`;
                    showToast(data.success ? 'Demo Request Sent' : 'Sync Notice', data.message, data.success ? 'success' : 'error');
                    loadDemoWalletAndIncoming();
                    return;
                } catch (_) {}
            }
            box.classList.remove('hidden');
            box.innerHTML = `<strong>Saved Offline (Pending Reconciliation)</strong><br>Ref: <code>${reqId}</code><br>Will auto-sync to <strong>${upi}</strong> when internet returns.`;
            showToast('Saved Offline', 'Demo request queued and will sync automatically when online.', 'info');
        });
    });
}

function initDemoWalletAndIncoming() {
    const seedBtn = document.getElementById('btn-seed-demo');
    if (seedBtn && !seedBtn.dataset.wired) {
        seedBtn.dataset.wired = '1';
        seedBtn.addEventListener('click', async () => {
            try {
                const res = await fetch('/api/offline/demo-seed', { method: 'POST' });
                const data = await res.json();
                showToast(data.success ? 'Demo Balance Ready' : 'Error', data.message, data.success ? 'success' : 'error');
                loadDemoWalletAndIncoming();
            } catch (_) {
                showToast('Offline', 'Connect to internet to load demo funds from Supabase.', 'error');
            }
        });
    }
    loadDemoWalletAndIncoming();
}

async function loadDemoWalletAndIncoming() {
    const balEl = document.getElementById('home-demo-balance');
    const incEl = document.getElementById('incoming-demo-requests');
    if (!balEl && !incEl) return;
    if (!navigator.onLine) return;

    try {
        const wRes = await fetch('/api/offline/wallet');
        const wData = await wRes.json();
        if (wData.success && balEl) {
            const bal = Number(wData.balance || 0);
            balEl.textContent = `₹${bal.toLocaleString('en-IN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`;
        }
    } catch (_) {}

    if (incEl) {
        try {
            const rRes = await fetch('/api/offline/requests');
            const rData = await rRes.json();
            const pending = (rData.requests || []).filter(r => r.status === 'awaiting_receiver');
            if (!pending.length) {
                incEl.classList.add('hidden');
                return;
            }
            incEl.classList.remove('hidden');
            incEl.innerHTML = `<h3><i class="fa-solid fa-inbox text-primary"></i> Incoming Demo Requests (${pending.length})</h3>` +
                pending.map(req => `
                    <div class="mt-2" style="padding:10px;border:1px solid var(--line);border-radius:12px;">
                        <div><strong>${req.sender_name || req.sender_upi}</strong> → <strong>₹${Number(req.amount).toFixed(2)}</strong></div>
                        <small class="text-secondary">${req.sender_upi} · ${req.note || 'Demo transfer'}</small>
                        <div class="mt-2" style="display:flex;gap:8px;">
                            <button type="button" class="btn btn-primary" style="flex:1;" onclick="respondDemoRequest('${req.id}', true)">Accept (Demo)</button>
                            <button type="button" class="btn btn-light-outline" style="flex:1;" onclick="respondDemoRequest('${req.id}', false)">Reject</button>
                        </div>
                    </div>
                `).join('');
        } catch (_) {}
    }
}

async function respondDemoRequest(requestId, accepted) {
    try {
        const res = await fetch('/api/offline/respond', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ id: requestId, accepted })
        });
        const data = await res.json();
        showToast(data.success ? 'Updated' : 'Error', data.message, data.success ? 'success' : 'error');
        loadDemoWalletAndIncoming();
    } catch (_) {
        showToast('Error', 'Unable to process request.', 'error');
    }
}

function initVoiceToPay() {
    const startVoice = (targetBoxId) => {
        const SpeechRecognition = window.SpeechRecognition || window.webkitSpeechRecognition;
        if (!SpeechRecognition) {
            showToast('Voice-to-Pay', 'Speech recognition is not supported in this browser.', 'info');
            return;
        }
        const recognition = new SpeechRecognition();
        const langMap = { en: 'en-IN', hi: 'hi-IN', te: 'te-IN', ta: 'ta-IN' };
        recognition.lang = langMap[localStorage.getItem('flowpay:lang') || 'en'] || 'en-IN';
        recognition.interimResults = false;
        recognition.onresult = (event) => {
            const transcript = event.results[0]?.[0]?.transcript || '';
            const amountMatch = transcript.match(/(\d+(?:\.\d{1,2})?)/);
            const upiMatch = transcript.match(/([A-Za-z0-9._-]{2,}@[A-Za-z0-9.-]{2,})/);
            const amount = amountMatch ? amountMatch[1] : '';
            const upi = upiMatch ? upiMatch[1] : '';
            const box = document.getElementById(targetBoxId);
            if (box) {
                box.classList.remove('hidden');
                box.innerHTML = `<p><strong>Voice Draft:</strong> "${transcript}"</p>
                    <p class="text-secondary">Amount: ₹${amount || '—'} · Recipient: ${upi || 'Enter UPI ID'}</p>
                    <button type="button" class="btn btn-primary w-100 mt-2" id="confirm-voice-draft">Confirm &amp; Fill Payment Form</button>`;
                document.getElementById('confirm-voice-draft')?.addEventListener('click', () => {
                    const upiInput = document.getElementById('receiver-upi');
                    const amtInput = document.getElementById('pay-amount');
                    if (upiInput && upi) upiInput.value = upi;
                    if (amtInput && amount) amtInput.value = amount;
                    if (!upiInput) {
                        window.location.href = `/pay?am=${encodeURIComponent(amount)}&pa=${encodeURIComponent(upi)}`;
                    }
                    box.classList.add('hidden');
                });
            }
        };
        recognition.onerror = () => showToast('Voice-to-Pay', 'Could not capture voice command. Please try again.', 'error');
        recognition.start();
        showToast('Voice-to-Pay Listening', 'Say e.g. "Pay 250 to rahul@bank"', 'info');
    };

    document.getElementById('btn-voice-pay')?.addEventListener('click', () => startVoice('smart-tool-panel'));
    document.getElementById('pay-voice-btn')?.addEventListener('click', () => startVoice('voice-confirm-box'));
}

function initSmartToolsHub() {
    const panel = document.getElementById('smart-tool-panel');
    if (!panel) return;

    document.getElementById('btn-nearby-discover')?.addEventListener('click', async () => {
        panel.classList.remove('hidden');
        panel.innerHTML = '<h3>Nearby FlowPay Discovery</h3><p class="text-secondary mt-1">Scanning for nearby &amp; verified FlowPay accounts…</p>';
        let recipientsHtml = '';
        try {
            const res = await fetch('/api/recipients');
            const data = await res.json();
            const list = data.recipients || [];
            if (list.length) {
                recipientsHtml = '<div class="mt-2"><strong>Verified FlowPay Devices / Contacts:</strong>' +
                    list.map(r => `<div class="mt-1"><a class="btn btn-light-outline w-100" href="/pay?pa=${encodeURIComponent(r.recipient_upi)}&pn=${encodeURIComponent(r.recipient_name)}">${r.recipient_name} (${r.recipient_upi})</a></div>`).join('') +
                    '</div>';
            }
        } catch (_) {}
        panel.innerHTML = `<h3>Nearby FlowPay Discovery</h3>
            <p class="text-secondary mt-1">Web NFC: ${'NDEFReader' in window ? 'Supported (Ready)' : 'Browser fallback'} · Bluetooth: ${navigator.bluetooth ? 'Available' : 'Use Tap to Pay / QR'}</p>
            ${recipientsHtml || '<p class="text-secondary mt-1">No nearby saved contacts yet. Save one in Emergency Pay or use Tap to Pay.</p>'}`;
        panel.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
    });

    document.getElementById('btn-emergency-mode')?.addEventListener('click', async () => {
        panel.classList.remove('hidden');
        panel.innerHTML = '<h3>Emergency Payment Mode</h3><p class="text-secondary mt-1">Loading trusted emergency recipients…</p>';
        try {
            const res = await fetch('/api/recipients');
            const data = await res.json();
            const trusted = (data.recipients || []).filter(r => r.is_emergency_trusted);
            if (!trusted.length) {
                panel.innerHTML = `<h3>Emergency Payment Mode</h3>
                    <p class="text-secondary mt-1">No emergency-trusted recipients saved yet. Lock a recipient below for one-tap access.</p>
                    <div class="mt-2"><input id="emg-name" class="form-control mb-2" placeholder="Recipient name"><input id="emg-upi" class="form-control mb-2" placeholder="name@bank"><button type="button" id="save-emg-btn" class="btn btn-primary w-100">Save &amp; Lock Emergency Contact</button></div>`;
                document.getElementById('save-emg-btn')?.addEventListener('click', async () => {
                    const r = await fetch('/api/recipients', {
                        method: 'POST',
                        headers: { 'Content-Type': 'application/json' },
                        body: JSON.stringify({
                            recipient_name: document.getElementById('emg-name').value,
                            recipient_upi: document.getElementById('emg-upi').value,
                            is_emergency_trusted: true
                        })
                    });
                    const d = await r.json();
                    showToast(d.success ? 'Saved' : 'Error', d.message, d.success ? 'success' : 'error');
                });
            } else {
                panel.innerHTML = '<h3>Emergency Trusted Recipients</h3>' + trusted.map(r =>
                    `<div class="mt-2"><a class="btn btn-light-outline w-100" href="/pay?pa=${encodeURIComponent(r.recipient_upi)}&pn=${encodeURIComponent(r.recipient_name)}">${r.recipient_name} (${r.recipient_upi})</a></div>`
                ).join('');
            }
        } catch (_) {
            panel.innerHTML = '<h3>Emergency Payment Mode</h3><p class="text-secondary">Unable to load trusted contacts offline.</p>';
        }
    });

    document.getElementById('btn-group-pay')?.addEventListener('click', () => {
        panel.classList.remove('hidden');
        panel.innerHTML = `<h3>Offline Group Payments</h3>
            <input id="grp-title" class="form-control mt-2" placeholder="Group title (e.g. Dinner Split)">
            <input id="grp-amount" type="number" class="form-control mt-2" placeholder="Total amount (₹)">
            <input id="grp-members" class="form-control mt-2" placeholder="Member UPI IDs (comma separated)">
            <button type="button" id="save-grp-btn" class="btn btn-primary w-100 mt-2">Create Group Payment Request</button>`;
        document.getElementById('save-grp-btn')?.addEventListener('click', async () => {
            const members = document.getElementById('grp-members').value.split(',').map(s => s.trim()).filter(Boolean);
            const r = await fetch('/api/groups', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({
                    title: document.getElementById('grp-title').value,
                    total_amount: document.getElementById('grp-amount').value,
                    members
                })
            });
            const d = await r.json();
            showToast(d.success ? 'Group Request Saved' : 'Error', d.message, d.success ? 'success' : 'error');
        });
    });

    document.getElementById('btn-reconcile-now')?.addEventListener('click', async () => {
        panel.classList.remove('hidden');
        panel.innerHTML = '<h3>Smart Transaction Reconciliation</h3><p class="text-secondary mt-1">Syncing offline requests &amp; checking status…</p>';
        try {
            await syncSavedOfflineRequests();
            const res = await fetch('/api/offline/reconcile', { method: 'POST' });
            const data = await res.json();
            panel.innerHTML = `<h3>Smart Transaction Reconciliation</h3><p class="text-secondary mt-1">${data.message}</p>`;
            loadDemoWalletAndIncoming();
        } catch (_) {
            panel.innerHTML = '<h3>Smart Transaction Reconciliation</h3><p class="text-secondary mt-1">Connect to internet to reconcile pending records.</p>';
        }
        panel.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
    });
}

function initMerchantDashboard() {
    const form = document.getElementById('merchant-profile-form');
    if (!form) return;
    fetch('/api/merchant').then(r => r.json()).then(data => {
        if (data.merchant) {
            document.getElementById('merchant-biz-name').value = data.merchant.business_name || '';
            document.getElementById('merchant-upi-id').value = data.merchant.merchant_upi || '';
            document.getElementById('merchant-category').value = data.merchant.category || 'Retail';
        }
    }).catch(() => {});

    form.addEventListener('submit', async (e) => {
        e.preventDefault();
        const res = await fetch('/api/merchant', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({
                business_name: document.getElementById('merchant-biz-name').value,
                merchant_upi: document.getElementById('merchant-upi-id').value,
                category: document.getElementById('merchant-category').value
            })
        });
        const data = await res.json();
        showToast(data.success ? 'Merchant Saved' : 'Error', data.message, data.success ? 'success' : 'error');
    });

    document.getElementById('merchant-gen-qr')?.addEventListener('click', () => {
        const upi = document.getElementById('merchant-upi-id').value.trim();
        const name = document.getElementById('merchant-biz-name').value.trim();
        const amt = document.getElementById('merchant-req-amount').value.trim();
        const out = document.getElementById('merchant-qr-output');
        if (!upi || !amt) {
            showToast('Merchant Request', 'Save your merchant UPI ID and enter an amount.', 'error');
            return;
        }
        const uri = `upi://pay?pa=${encodeURIComponent(upi)}&pn=${encodeURIComponent(name || 'Merchant')}&am=${encodeURIComponent(amt)}&cu=INR`;
        out.classList.remove('hidden');
        out.innerHTML = `<strong>Merchant Payment Request URI:</strong><br><code>${uri}</code>`;
    });
}

function initSupportSecurityModules() {
    const tamperEl = document.getElementById('tamper-status-text');
    if (tamperEl) {
        const secureCtx = window.isSecureContext;
        tamperEl.textContent = secureCtx
            ? 'Integrity Check Passed: Secure HTTPS/localhost context active.'
            : 'Integrity Warning: Non-secure HTTP context detected.';
    }
    document.getElementById('register-trusted-device')?.addEventListener('click', async () => {
        const fp = btoa(`${navigator.platform}|${navigator.language}|${screen.width}x${screen.height}`).slice(0, 48);
        const res = await fetch('/api/devices', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({
                device_fingerprint: fp,
                device_name: navigator.userAgent.slice(0, 60),
                integrity_status: window.isSecureContext ? 'verified' : 'flagged'
            })
        });
        const data = await res.json();
        showToast(data.success ? 'Device Registered' : 'Error', data.message, data.success ? 'success' : 'error');
    });
    document.getElementById('offline-limits-form')?.addEventListener('submit', async (e) => {
        e.preventDefault();
        const res = await fetch('/api/limits', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({
                per_txn_limit: document.getElementById('limit-per-txn').value,
                daily_limit: document.getElementById('limit-daily').value,
                cumulative_offline_limit: 5000
            })
        });
        const data = await res.json();
        showToast(data.success ? 'Limits Saved' : 'Error', data.message, data.success ? 'success' : 'error');
    });
}
