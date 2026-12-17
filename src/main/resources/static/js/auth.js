/* Authentication: JWT storage, sign-in screen, session restore and effective permissions. */

import { $, el, initialOf, LOGIN_URL, NO_PERMISSION, state, TOKEN_KEY } from './core.js';
import { apiAjax, fillAlert, problemFromXhr, showToast } from './api.js';
import { resetDashboardDom } from './datatable.js';
import { clearAccessDom } from './admin.js';
import { applyRoute, closeSidebar, refreshApiStatus, setApiStatus, setTopbar } from './main.js';

/* ---------------------------------------------------------------------
 * Authentication: JWT storage, sign-in screen and effective permissions
 * ------------------------------------------------------------------- */
export function getToken() {
    try {
        return window.localStorage.getItem(TOKEN_KEY) || '';
    } catch (ignored) {
        return '';
    }
}

export function setToken(token) {
    try {
        window.localStorage.setItem(TOKEN_KEY, token);
    } catch (ignored) {
        // Storage unavailable: the session still works until this page is reloaded.
    }
}

export function clearToken() {
    try {
        window.localStorage.removeItem(TOKEN_KEY);
    } catch (ignored) {
        // ignore
    }
}

export function isJwtUsable(token) {
    if (!token || typeof token !== 'string') {
        return false;
    }
    var parts = token.split('.');
    if (parts.length !== 3) {
        return false;
    }
    try {
        var base64 = parts[1].replace(/-/g, '+').replace(/_/g, '/');
        while (base64.length % 4) {
            base64 += '=';
        }
        var binary = window.atob(base64);
        var bytes = new Uint8Array(binary.length);
        for (var i = 0; i < binary.length; i += 1) {
            bytes[i] = binary.charCodeAt(i);
        }
        var payload = JSON.parse(new TextDecoder('utf-8').decode(bytes));
        return !!(payload && typeof payload.exp === 'number' && payload.exp * 1000 > Date.now());
    } catch (ignored) {
        return false;
    }
}

export function isSuperAdmin() {
    return !!(state.auth.user && state.auth.user.superAdmin);
}

export function permissionFor(moduleName) {
    if (isSuperAdmin()) {
        return { canCreate: true, canRead: true, canUpdate: true, canDelete: true };
    }
    var grant = state.auth.permissions ? state.auth.permissions[moduleName] : null;
    return grant && typeof grant === 'object' ? grant : NO_PERMISSION;
}

export function can(moduleName, action) {
    var grant = permissionFor(moduleName);
    return !!(grant && grant[action]);
}

export function visibleModules() {
    return state.modules.filter(function (module) {
        return can(module.moduleName, 'canRead');
    });
}

export function userHasRole(role) {
    var roles = state.auth.user && Array.isArray(state.auth.user.roles) ? state.auth.user.roles : [];
    return roles.indexOf(String(role)) >= 0;
}

export function workflowEnabled(module) {
    return !!(module && module.workflow && module.workflow.enabled
        && Array.isArray(module.workflow.transitions));
}

export function workflowStatusLabel(status) {
    var text = status === null || status === undefined ? '' : String(status);
    return text ? text.replace(/_/g, ' ') : '—';
}

export function workflowBadge(status) {
    var text = status === null || status === undefined ? '' : String(status).trim();
    var $badge = el('span', 'wf-badge');
    if (!text) {
        $badge.addClass('is-other').text('—');
        return $badge;
    }
    if (text === 'DRAFT') {
        $badge.addClass('is-draft');
    } else if (text === 'PENDING_REVIEW' || text === 'PENDING') {
        $badge.addClass('is-pending');
    } else if (text === 'APPROVED') {
        $badge.addClass('is-approved');
    } else if (text === 'REJECTED') {
        $badge.addClass('is-rejected');
    } else {
        $badge.addClass('is-other');
    }
    return $badge.text(workflowStatusLabel(text)).attr('title', text);
}

export function permittedTransitions(module, row) {
    if (!workflowEnabled(module) || !row) {
        return [];
    }
    var status = row.workflow_status;
    return module.workflow.transitions.filter(function (transition) {
        if (!transition || transition.from !== status) {
            return false;
        }
        var roles = Array.isArray(transition.allowedRoles) ? transition.allowedRoles : [];
        for (var i = 0; i < roles.length; i++) {
            if (userHasRole(roles[i])) {
                return true;
            }
        }
        return false;
    });
}

export function findWorkflowTransition(module, fromStatus, toStatus) {
    if (!workflowEnabled(module)) {
        return null;
    }
    var found = null;
    module.workflow.transitions.forEach(function (transition) {
        if (transition && transition.from === fromStatus && transition.to === toStatus) {
            found = transition;
        }
    });
    return found;
}

export function renderUserChip() {
    var user = state.auth.user;
    var $chip = $('#userChip');
    if (!user) {
        $chip.addClass('d-none');
        return;
    }
    var fullName = user.fullName ? String(user.fullName).trim() : '';
    var roleText = user.superAdmin
        ? 'SUPER_ADMIN'
        : (user.roles && user.roles.length ? user.roles.join(', ') : 'No role');
    $('#userAvatar').text(initialOf(fullName || user.username));
    $('#userName').text(user.username);
    $('#userRoles').text(roleText).attr('title', roleText);
    $chip.attr('title', (fullName || user.username) + (user.email ? ' · ' + user.email : '')).removeClass('d-none');
}

export function applyPermissionUI() {
    var admin = !!state.auth.user && isSuperAdmin();
    $('#openAiBtn, [data-nav="studio"], #adminNav, #overviewAiBtn, #overviewNewBtn, #overviewEmptyActions, #dataEditSchemaBtn')
        .toggleClass('d-none', !admin);
}

export function setWorkspaceInert(inert) {
    try {
        $('.workspace').prop('inert', !!inert);
    } catch (ignored) {
        // Older browsers: the full-screen overlay still blocks pointer input.
    }
}

export function showAuthChecking() {
    $('#authScreen').removeClass('d-none');
    $('#authPanel').addClass('d-none');
    $('#authChecking').removeClass('d-none');
    setWorkspaceInert(true);
}

export function showAuthPanel(notice) {
    $('#authChecking').addClass('d-none');
    $('#authPanel').removeClass('d-none');
    $('#authScreen').removeClass('d-none');
    setWorkspaceInert(true);
    $('#loginSubmitBtn').prop('disabled', false).text('Sign in');
    var $alert = $('#authAlert');
    if (notice) {
        fillAlert($alert.removeClass('d-none'), { kind: notice.kind || 'danger', text: notice.title || '' }, notice.messages || []);
    } else {
        $alert.addClass('d-none').empty().removeClass('alert-danger alert-warning alert-info alert-success');
    }
    window.setTimeout(function () {
        var $target = String($('#loginUsername').val() || '').length ? $('#loginPassword') : $('#loginUsername');
        $target.trigger('focus');
    }, 30);
}

export function hideAuthScreen() {
    $('#authScreen').addClass('d-none');
    setWorkspaceInert(false);
}

export function resetWorkspace() {
    $('.modal.show').each(function () {
        var instance = bootstrap.Modal.getInstance(this);
        if (instance) {
            instance.hide();
        }
    });
    closeSidebar();
    $('#toastContainer').empty();
    state.auth.user = null;
    state.auth.permissions = {};
    state.modules = [];
    state.modulesByName = {};
    state.modulesLoaded = false;
    state.modulesRequest = null;
    state.data = null;
    state.record = null;
    state.pendingDelete = null;
    state.pendingTransition = null;
    state.audit = null;
    state.studio = null;
    state.access = null;
    state.dashboard = null;
    state.lookups = {};
    $('#moduleNav').empty().append(el('div', 'side-placeholder').text('Loading modules…'));
    $('#overviewModules').empty();
    resetDashboardDom();
    $('#dataExportBtn').prop('disabled', false).text('Export CSV');
    $('#overviewEmpty').addClass('d-none');
    $('#statModules, #statFields, #statSoftDelete').text('–');
    $('#dataHead, #dataBody').empty();
    $('#dataAlert').addClass('d-none').empty();
    $('#dataTableWrap').addClass('d-none');
    $('#dataEmpty').addClass('d-none');
    $('#dataRange, #dataPageInfo').text('');
    $('#studioFields').empty();
    $('#studioPreview').text('{}');
    $('#studioNoFields').addClass('d-none');
    $('#studioFieldCount').text('0');
    $('#userChip').addClass('d-none');
    $('#userAvatar, #userName, #userRoles').text('');
    clearAccessDom();
    $('.view').addClass('d-none');
    setTopbar('Workspace', 'Overview');
    setApiStatus('is-loading', 'Signed out');
}

export function handleUnauthorized() {
    if (!state.auth.user) {
        showAuthPanel();
        return;
    }
    var previousName = state.auth.user.username;
    clearToken();
    resetWorkspace();
    $('#loginUsername').val(previousName || '');
    $('#loginPassword').val('');
    showAuthPanel({
        kind: 'warning',
        title: 'Session expired',
        messages: ['Your session is no longer valid. Please sign in again.']
    });
}

export function signOut(notice) {
    var previousName = state.auth.user ? state.auth.user.username : '';
    clearToken();
    resetWorkspace();
    $('#loginUsername').val(previousName || '');
    $('#loginPassword').val('');
    showAuthPanel(notice ? { kind: 'info', title: '', messages: [notice] } : null);
}

export function enterWorkspace(user) {
    var permissions = user && user.permissions && typeof user.permissions === 'object' ? user.permissions : {};
    state.auth.user = {
        id: user.id,
        username: user.username,
        fullName: user.fullName || '',
        email: user.email || '',
        roles: Array.isArray(user.roles) ? user.roles.slice() : [],
        superAdmin: !!user.superAdmin
    };
    state.auth.permissions = permissions;
    state.modules = [];
    state.modulesByName = {};
    state.modulesLoaded = false;
    state.modulesRequest = null;
    state.data = null;
    state.record = null;
    state.pendingDelete = null;
    state.pendingTransition = null;
    state.audit = null;
    state.studio = null;
    state.access = null;
    state.dashboard = null;
    state.lookups = {};
    resetDashboardDom();
    $('#loginPassword').val('');
    hideAuthScreen();
    renderUserChip();
    applyPermissionUI();
    refreshApiStatus();
    applyRoute();
}

export function submitLogin() {
    var username = String($('#loginUsername').val() || '').trim();
    var password = String($('#loginPassword').val() || '');
    var $alert = $('#authAlert');
    var $btn = $('#loginSubmitBtn');
    if (!username || !password) {
        fillAlert($alert.removeClass('d-none'),
            { kind: 'danger', text: 'Enter your username and password.' }, []);
        $(username ? '#loginPassword' : '#loginUsername').trigger('focus');
        return;
    }
    $alert.addClass('d-none').empty().removeClass('alert-danger alert-warning alert-info alert-success');
    $btn.prop('disabled', true).text('Signing in…');
    apiAjax({
        url: LOGIN_URL,
        method: 'POST',
        contentType: 'application/json',
        data: JSON.stringify({ username: username, password: password }),
        timeout: 15000,
        skipAuthRedirect: true
    }).done(function (response) {
        var token = response && response.token ? String(response.token) : '';
        var user = response && response.user ? response.user : null;
        if (!token || !user || !user.username) {
            fillAlert($alert.removeClass('d-none'), { kind: 'danger', text: 'Unexpected login response' },
                ['The server did not return a valid session.']);
            return;
        }
        // The login response carries permissions next to the user profile,
        // while /api/auth/me returns them on the same object.
        var profile = $.extend({}, user, {
            permissions: (response && response.permissions) || user.permissions || {}
        });
        setToken(token);
        enterWorkspace(profile);
        showToast('Signed in as ' + state.auth.user.username);
    }).fail(function (xhr) {
        var problem = problemFromXhr(xhr);
        var invalid = !!xhr && xhr.status === 401;
        fillAlert($alert.removeClass('d-none'),
            { kind: 'danger', text: invalid ? 'Sign-in failed' : problem.title },
            [invalid ? 'Invalid username or password.' : (problem.messages[0] || 'Could not sign in. Try again.')]);
        $('#loginPassword').val('').trigger('focus');
    }).always(function () {
        $btn.prop('disabled', false).text('Sign in');
    });
}

export function restoreSession() {
    showAuthChecking();
    apiAjax({
        url: '/api/auth/me',
        method: 'GET',
        cache: false,
        timeout: 10000,
        skipAuthRedirect: true
    }).done(function (user) {
        if (user && user.username) {
            enterWorkspace(user);
        } else {
            clearToken();
            showAuthPanel();
        }
    }).fail(function (xhr) {
        clearToken();
        if (xhr && xhr.status === 401) {
            showAuthPanel({
                kind: 'warning',
                title: 'Session expired',
                messages: ['Please sign in again to continue.']
            });
        } else {
            var problem = problemFromXhr(xhr);
            showAuthPanel({ kind: 'danger', title: 'Could not verify your session', messages: problem.messages });
        }
    });
}

export function initAuth() {
    renderUserChip();
    applyPermissionUI();
    var token = getToken();
    if (!token || !isJwtUsable(token)) {
        clearToken();
        showAuthPanel();
        return;
    }
    restoreSession();
}

// Every $.ajax call (including apiAjax's) picks up the bearer token here.
$.ajaxSetup({
    beforeSend: function (xhr, settings) {
        var token = getToken();
        var url = settings && settings.url ? String(settings.url) : '';
        if (token && url.indexOf(LOGIN_URL) === -1) {
            xhr.setRequestHeader('Authorization', 'Bearer ' + token);
        }
    }
});
