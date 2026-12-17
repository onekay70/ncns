/* Virtual waiting room: polls GET /api/queue/status every 5 seconds until admitted. */
(function () {
    'use strict';

    var POLL_INTERVAL_MS = 5000;

    var els = {
        position: document.getElementById('queuePosition'),
        wait: document.getElementById('queueWait'),
        ahead: document.getElementById('queueAhead'),
        length: document.getElementById('queueLength'),
        capacity: document.getElementById('queueCapacity'),
        progress: document.getElementById('queueProgressBar'),
        alert: document.getElementById('queueAlert'),
        refresh: document.getElementById('queueRefreshText')
    };
    var timer = null;

    function formatWait(seconds) {
        var total = Math.max(0, Math.round(Number(seconds) || 0));
        if (total < 60) {
            return total + (total === 1 ? ' second' : ' seconds');
        }
        var minutes = Math.floor(total / 60);
        var rest = total % 60;
        if (minutes >= 60) {
            var hours = Math.floor(minutes / 60);
            var remMinutes = minutes % 60;
            return hours + (hours === 1 ? ' hour' : ' hours')
                + (remMinutes ? ' ' + remMinutes + ' min' : '');
        }
        return minutes + (minutes === 1 ? ' minute' : ' minutes')
            + (rest ? ' ' + rest + ' s' : '');
    }

    function showError(message) {
        els.alert.textContent = message;
        els.alert.classList.remove('d-none');
    }

    function hideError() {
        els.alert.textContent = '';
        els.alert.classList.add('d-none');
    }

    function render(data) {
        var position = Math.max(0, Number(data.position) || 0);
        var queueLength = Math.max(0, Number(data.queueLength) || 0);
        var ahead = Math.max(0, Number(data.ahead) || 0);
        var activeUsers = Math.max(0, Number(data.activeUsers) || 0);
        var maxActiveUsers = Math.max(0, Number(data.maxActiveUsers) || 0);

        els.position.textContent = position > 0 ? String(position) : '—';
        els.wait.textContent = formatWait(data.estimatedWaitSeconds);
        els.ahead.textContent = String(ahead);
        els.length.textContent = String(queueLength);
        els.capacity.textContent = activeUsers + ' / ' + maxActiveUsers;

        // How close the visitor is to the front; purely decorative.
        var closeness = queueLength > 0 && position > 0
            ? Math.round(100 * (queueLength - position + 1) / queueLength)
            : 0;
        els.progress.style.width = Math.max(6, Math.min(100, closeness)) + '%';

        var interval = Math.max(1, Number(data.pollIntervalSeconds) || 5);
        els.refresh.textContent = 'Checking again every ' + interval + ' seconds…';
    }

    function schedule() {
        if (timer) {
            window.clearTimeout(timer);
        }
        timer = window.setTimeout(poll, POLL_INTERVAL_MS);
    }

    function poll() {
        timer = null;
        window.fetch('/api/queue/status', {
            method: 'GET',
            credentials: 'same-origin',
            cache: 'no-store',
            headers: { 'Accept': 'application/json' }
        }).then(function (response) {
            if (!response.ok) {
                throw new Error('The waiting room is temporarily unavailable (HTTP ' + response.status + ').');
            }
            return response.json();
        }).then(function (data) {
            if (!data || data.enabled === false || data.admitted === true) {
                hideError();
                els.refresh.textContent = 'A spot opened up — taking you in…';
                window.location.replace('/');
                return;
            }
            hideError();
            render(data);
            schedule();
        }).catch(function (error) {
            var detail = error && error.message ? error.message : 'Network error.';
            showError(detail + ' Retrying automatically.');
            schedule();
        });
    }

    poll();
})();
