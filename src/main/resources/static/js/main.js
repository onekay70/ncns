/* NoCode Workspace UI - entry module: routing, API status pill, event wiring and boot. */

import { $, DEFAULT_WORKFLOW_STATUS, PERMISSION_KEYS, state, UPLOAD_MAX_BYTES } from './core.js';
import {
    can,
    handleUnauthorized,
    initAuth,
    isSuperAdmin,
    signOut,
    submitLogin,
    workflowEnabled,
} from './auth.js';
import { apiAjax, setUnauthorizedHandler, showToast } from './api.js';
import {
    confirmDelete,
    currentSort,
    downloadStoredFile,
    exportDataCsv,
    findRow,
    formatBytes,
    loadDashboard,
    loadDataList,
    loadModules,
    openDeleteModal,
    openRecordModal,
    renderDataMeta,
    showDataView,
    submitRecordForm,
} from './datatable.js';
import { confirmTransition, openAuditModal, openTransitionModal } from './workflow.js';
import {
    applyStudioControlChange,
    applyStudioTransitionChange,
    blankField,
    blankTransition,
    deployStudioBlueprint,
    ensureStudioReady,
    exportBlueprintBundle,
    generateBlueprintFromPrompt,
    initStudioNew,
    loadBlueprintImportFile,
    loadStudioModule,
    openAiModal,
    openBlueprintImportModal,
    renderStudioFields,
    renderStudioWorkflow,
    resetBlueprintImportForm,
    slugifyModule,
    submitBlueprintImport,
    updateStudioPreview,
} from './studio.js';
import {
    accessDraftDirty,
    accessEnsure,
    accessLoadUsersOnly,
    accessMatrixEditable,
    accessRefresh,
    accessRenderMatrix,
    accessRenderUsers,
    accessResetDraft,
    accessSavePermissions,
    accessSelectRole,
    accessSubmitResetPassword,
    accessSubmitRoleForm,
    accessSubmitUserForm,
    accessSyncMatrixButtons,
    accessToggleUserActive,
    clearAccessAlert,
    findAccessUser,
    openAccessConfirm,
    openResetPasswordModal,
    openRoleModal,
    openUserModal,
    runAccessConfirm,
    showAccessView,
} from './admin.js';

// Any 401/expired token from apiAjax sends the user back to the sign-in screen.
setUnauthorizedHandler(handleUnauthorized);

/* ---------------------------------------------------------------------
 * Sidebar, routing, topbar
 * ------------------------------------------------------------------- */
export function closeSidebar() {
    $('#sidebar').removeClass('show');
    $('#sidebarBackdrop').removeClass('show');
}

export function parseHash() {
    var hash = window.location.hash || '';
    if (hash.indexOf('#/data/') === 0) {
        var name = hash.slice('#/data/'.length);
        try {
            name = decodeURIComponent(name);
        } catch (ignored) {
            // keep raw value
        }
        return { view: 'data', moduleName: name };
    }
    if (hash === '#/studio') {
        return { view: 'studio' };
    }
    if (hash === '#/access') {
        return { view: 'access' };
    }
    return { view: 'overview' };
}

export function navigate(hash) {
    if (window.location.hash === hash) {
        applyRoute();
    } else {
        window.location.hash = hash;
    }
}

export function setTopbar(crumb, title) {
    $('#topbarCrumb').text(crumb);
    $('#topbarTitle').text(title);
    document.title = title + ' · NoCode Workspace';
}

export function markActiveSidebar(route) {
    var active = route || parseHash();
    $('.side-link').removeClass('is-active');
    $('.side-module').removeClass('is-active');
    if (active.view === 'data') {
        $('.side-module').each(function () {
            if ($(this).attr('data-module') === active.moduleName) {
                $(this).addClass('is-active');
            }
        });
    } else {
        $('.side-link').each(function () {
            if ($(this).attr('data-nav') === active.view) {
                $(this).addClass('is-active');
            }
        });
    }
}

export function denyModuleRoute(moduleName) {
    $('.view').addClass('d-none');
    $('#view-overview').removeClass('d-none');
    setTopbar('Workspace', 'Overview');
    var exists = !!state.modulesByName[moduleName];
    showToast(exists
        ? 'You do not have access to module "' + moduleName + '".'
        : 'Module "' + moduleName + '" was not found.', true);
    navigate('#/overview');
}

export function applyRoute() {
    if (!state.auth.user) {
        return;
    }
    var route = parseHash();
    closeSidebar();
    if (route.view === 'studio' && !isSuperAdmin()) {
        showToast('App Studio is only available to SUPER_ADMIN users.', true);
        navigate('#/overview');
        return;
    }
    if (route.view === 'access' && !isSuperAdmin()) {
        showToast('Users & Roles is only available to SUPER_ADMIN users.', true);
        navigate('#/overview');
        return;
    }
    if (route.view === 'data') {
        var module = state.modulesByName[route.moduleName];
        if (!module || !can(route.moduleName, 'canRead')) {
            $('.view').addClass('d-none');
            $('#view-overview').removeClass('d-none');
            setTopbar('Workspace', 'Overview');
            if (state.modulesLoaded) {
                denyModuleRoute(route.moduleName);
                return;
            }
            loadModules(false).done(function () {
                if (!state.auth.user) {
                    return;
                }
                if (state.modulesByName[route.moduleName] && can(route.moduleName, 'canRead')) {
                    showDataView(route.moduleName);
                } else {
                    denyModuleRoute(route.moduleName);
                }
            });
            return;
        }
        showDataView(route.moduleName);
        return;
    }
    $('.view').addClass('d-none');
    if (route.view === 'access') {
        showAccessView();
        return;
    }
    if (route.view === 'studio') {
        $('#view-studio').removeClass('d-none');
        setTopbar('App Studio', 'Module builder');
        ensureStudioReady();
        loadModules(false);
    } else {
        $('#view-overview').removeClass('d-none');
        setTopbar('Workspace', 'Overview');
        loadModules(false);
        loadDashboard();
    }
    markActiveSidebar(route);
}

/* ---------------------------------------------------------------------
 * API status pill + view refresh
 * ------------------------------------------------------------------- */
export function setApiStatus(kind, text) {
    var $pill = $('#apiStatus');
    $pill.removeClass('is-loading is-live is-error').addClass(kind);
    $('#apiStatusText').text(text);
}

export function refreshApiStatus() {
    if (!state.auth.user) {
        return;
    }
    apiAjax({ url: '/api/system/status', method: 'GET', cache: false, timeout: 8000 })
        .done(function () {
            if (state.auth.user) {
                setApiStatus('is-live', 'API online');
            }
        })
        .fail(function (xhr) {
            // A 401 is handled by apiAjax (sign-in screen); only genuine outages show offline.
            if (state.auth.user && xhr && xhr.status !== 401) {
                setApiStatus('is-error', 'API offline');
            }
        });
}

export function refreshActiveView() {
    if (!state.auth.user) {
        return;
    }
    var route = parseHash();
    if (route.view === 'studio' && !isSuperAdmin()) {
        navigate('#/overview');
        return;
    }
    if (route.view === 'access') {
        if (!isSuperAdmin()) {
            navigate('#/overview');
            return;
        }
        accessRefresh();
        return;
    }
    if (route.view === 'data') {
        loadModules(true).done(function () {
            if (!state.auth.user) {
                return;
            }
            if (state.modulesByName[route.moduleName] && can(route.moduleName, 'canRead')) {
                var module = state.modulesByName[route.moduleName];
                renderDataMeta(module);
                loadDataList();
            } else {
                navigate('#/overview');
            }
        });
    } else if (route.view === 'studio') {
        loadModules(true).done(function () {
            showToast('Module list refreshed');
        });
    } else {
        loadModules(true).done(function () {
            loadDashboard();
            showToast('Workspace refreshed');
        });
    }
}

/* ---------------------------------------------------------------------
 * Event wiring + boot
 * ------------------------------------------------------------------- */
$(function () {
    // Sidebar
    $('#sidebarToggle').on('click', function () {
        $('#sidebar').addClass('show');
        $('#sidebarBackdrop').addClass('show');
    });
    $('#sidebarClose, #sidebarBackdrop').on('click', closeSidebar);
    $(document).on('keydown', function (event) {
        if (event.key === 'Escape') {
            closeSidebar();
        }
    });
    $('#refreshModulesBtn').on('click', function () {
        var $btn = $(this).prop('disabled', true);
        loadModules(true).always(function () {
            $btn.prop('disabled', false);
        });
    });
    $(window).on('hashchange', applyRoute);

    // Topbar
    $('#topbarRefreshBtn').on('click', refreshActiveView);

    // Overview / AI
    $('#openAiBtn, #overviewAiBtn, #overviewEmptyAiBtn').on('click', openAiModal);
    $(document).on('click', '[data-studio-module]', function () {
        loadStudioModule($(this).attr('data-studio-module'));
        navigate('#/studio');
    });

    // Data table toolbar
    var searchTimer = null;
    $('#dataSearch').on('input', function () {
        var value = String($(this).val() || '');
        window.clearTimeout(searchTimer);
        searchTimer = window.setTimeout(function () {
            if (!state.data || state.data.q === value) {
                return;
            }
            state.data.q = value;
            state.data.page = 0;
            loadDataList();
        }, 300);
    });
    $('#dataSize').on('change', function () {
        if (!state.data) {
            return;
        }
        state.data.size = parseInt($(this).val(), 10) || 20;
        state.data.page = 0;
        loadDataList();
    });
    $('#dataRefreshBtn').on('click', loadDataList);
    $('#dataExportBtn').on('click', exportDataCsv);
    $('#dataNewBtn').on('click', function () {
        openRecordModal('create', null);
    });
    $('#dataEditSchemaBtn').on('click', function () {
        if (!state.data) {
            return;
        }
        loadStudioModule(state.data.moduleName);
        navigate('#/studio');
    });
    $('#dataTable').on('click', '[data-sort-field]', function () {
        if (!state.data) {
            return;
        }
        var field = $(this).attr('data-sort-field');
        var sort = currentSort();
        var dir = sort.field === field && sort.dir === 'asc' ? 'desc' : 'asc';
        state.data.sort = field + ',' + dir;
        state.data.page = 0;
        loadDataList();
    });
    $('#dataTable').on('click', '[data-row-action]', function () {
        if (!state.data) {
            return;
        }
        var module = state.modulesByName[state.data.moduleName];
        if (!module) {
            return;
        }
        var action = $(this).attr('data-row-action');
        var id = parseInt($(this).attr('data-id'), 10);
        if (action === 'edit') {
            var row = findRow(id);
            if (row) {
                openRecordModal('edit', row);
            }
        } else if (action === 'delete') {
            openDeleteModal(module, id);
        } else if (action === 'audit') {
            openAuditModal(module, id);
        } else if (action === 'transition') {
            var transitionAction = $(this).attr('data-transition-action');
            var targetRow = findRow(id);
            if (!targetRow || !workflowEnabled(module)) {
                return;
            }
            var transition = null;
            module.workflow.transitions.forEach(function (item) {
                if (item && item.action === transitionAction) {
                    transition = item;
                }
            });
            if (transition) {
                openTransitionModal(module, targetRow, transition);
            }
        }
    });
    $('#dataPrevBtn').on('click', function () {
        if (state.data && state.data.page > 0) {
            state.data.page -= 1;
            loadDataList();
        }
    });
    $('#dataNextBtn').on('click', function () {
        if (state.data && state.data.page < state.data.totalPages - 1) {
            state.data.page += 1;
            loadDataList();
        }
    });

    // Record modal
    $('#recordForm').on('submit', function (event) {
        event.preventDefault();
        submitRecordForm();
    });
    $('#deleteConfirmBtn').on('click', confirmDelete);
    $('#transitionForm').on('submit', function (event) {
        event.preventDefault();
        confirmTransition();
    });
    $('#transitionModal').on('hidden.bs.modal', function () {
        state.pendingTransition = null;
    });
    $(document).on('click', '[data-file-ref]', function (event) {
        event.preventDefault();
        downloadStoredFile($(this).attr('data-file-ref'));
    });
    $('#recordFormFields').on('change', '[data-upload-input]', function () {
        var $input = $(this);
        var fieldName = $input.attr('data-upload-input');
        var $wrap = $input.closest('.upload-field');
        var $pending = $wrap.find('.upload-pending');
        $input.removeClass('is-invalid');
        var file = this.files && this.files[0];
        if (file) {
            var text = 'Selected: ' + file.name + ' (' + formatBytes(file.size) + ') — uploads when you save.';
            if (file.size > UPLOAD_MAX_BYTES) {
                text = 'Selected: ' + file.name + ' (' + formatBytes(file.size) + ') — larger than the 10 MB limit.';
                $pending.addClass('is-bad');
            } else {
                $pending.removeClass('is-bad');
            }
            $pending.text(text).removeClass('d-none');
        } else {
            $pending.addClass('d-none').removeClass('is-bad').text('');
        }
        var $error = $('#recordFormFields .field-error[data-error-for="' + fieldName + '"]');
        $error.removeClass('is-visible').text('');
    });
    $('#recordFormFields').on('click', '.upload-remove', function () {
        var $wrap = $(this).closest('.upload-field');
        var fieldName = $wrap.attr('data-upload-field');
        $wrap.find('[data-field]').val('');
        $wrap.find('[data-upload-input]').val('').removeClass('is-invalid');
        $wrap.find('.upload-current').addClass('d-none');
        $wrap.find('.upload-pending').addClass('d-none').removeClass('is-bad').text('');
        var $error = $('#recordFormFields .field-error[data-error-for="' + fieldName + '"]');
        $error.removeClass('is-visible').text('');
    });

    // Studio: module meta
    $('#studioModuleName').on('input', function () {
        if (!state.studio) {
            return;
        }
        state.studio.nameTouched = true;
        state.studio.moduleName = String($(this).val() || '').trim();
        updateStudioPreview();
    });
    $('#studioLabel').on('input', function () {
        if (!state.studio) {
            return;
        }
        state.studio.label = String($(this).val() || '');
        if (!state.studio.isUpdate && !state.studio.nameTouched) {
            var slug = slugifyModule(state.studio.label);
            state.studio.moduleName = slug;
            $('#studioModuleName').val(slug);
        }
        updateStudioPreview();
    });
    $('#studioSoftDelete').on('change', function () {
        if (!state.studio) {
            return;
        }
        state.studio.softDelete = $(this).prop('checked');
        updateStudioPreview();
    });
    $('#studioWorkflowEnabled').on('change', function () {
        if (!state.studio) {
            return;
        }
        if (!state.studio.workflow) {
            state.studio.workflow = {
                enabled: false,
                initialStatus: DEFAULT_WORKFLOW_STATUS,
                transitions: []
            };
        }
        state.studio.workflow.enabled = $(this).prop('checked');
        if (state.studio.workflow.enabled && !state.studio.workflow.transitions.length) {
            state.studio.workflow.transitions.push(blankTransition());
        }
        renderStudioWorkflow();
        updateStudioPreview();
    });
    $('#studioWorkflowInitialStatus').on('input', function () {
        if (!state.studio) {
            return;
        }
        if (!state.studio.workflow) {
            state.studio.workflow = {
                enabled: false,
                initialStatus: DEFAULT_WORKFLOW_STATUS,
                transitions: []
            };
        }
        state.studio.workflow.initialStatus = String($(this).val() || '');
        updateStudioPreview();
    });
    $('#studioAddTransitionBtn').on('click', function () {
        if (!state.studio || !state.studio.workflow) {
            return;
        }
        state.studio.workflow.transitions.push(blankTransition());
        renderStudioWorkflow();
        updateStudioPreview();
        var $last = $('#studioTransitions .wf-transition-row').last();
        $last.find('[data-wf-prop="action"]').trigger('focus');
    });
    $('#studioTransitions').on('input', 'input[type="text"]', function () {
        applyStudioTransitionChange($(this));
    });
    $('#studioTransitions').on('change', 'input[type="checkbox"]', function () {
        applyStudioTransitionChange($(this));
    });
    $('#studioTransitions').on('click', '[data-transition-remove]', function () {
        if (!state.studio || !state.studio.workflow) {
            return;
        }
        var index = parseInt($(this).closest('.wf-transition-row').attr('data-index'), 10);
        if (isNaN(index)) {
            return;
        }
        state.studio.workflow.transitions.splice(index, 1);
        renderStudioWorkflow();
        updateStudioPreview();
    });
    $('#studioLoadSelect').on('change', function () {
        var value = $(this).val();
        if (value) {
            loadStudioModule(value);
        }
    });
    $('#studioNewBtn').on('click', initStudioNew);
    $('#studioAddFieldBtn').on('click', function () {
        if (!state.studio) {
            return;
        }
        state.studio.fields.push(blankField());
        renderStudioFields();
        updateStudioPreview();
        var $last = $('#studioFields .field-card').last();
        $last.find('[data-prop="name"]').trigger('focus');
    });
    $('#studioFields').on('click', '[data-field-action]', function () {
        if (!state.studio) {
            return;
        }
        var action = $(this).attr('data-field-action');
        var index = parseInt($(this).closest('.field-card').attr('data-index'), 10);
        var fields = state.studio.fields;
        var field = fields[index];
        if (!field) {
            return;
        }
        if (action === 'remove') {
            if (field.locked) {
                return;
            }
            fields.splice(index, 1);
        } else if (action === 'up' && index > 0) {
            var movedUp = fields.splice(index, 1)[0];
            fields.splice(index - 1, 0, movedUp);
        } else if (action === 'down' && index < fields.length - 1) {
            var movedDown = fields.splice(index, 1)[0];
            fields.splice(index + 1, 0, movedDown);
        }
        renderStudioFields();
        updateStudioPreview();
    });
    $('#studioFields').on('input', 'input[type="text"], input[type="number"], textarea', function () {
        applyStudioControlChange($(this));
    });
    $('#studioFields').on('change', 'select, input[type="checkbox"], input[type="date"], input[type="datetime-local"]', function () {
        applyStudioControlChange($(this));
    });
    $('#studioDeployBtn').on('click', deployStudioBlueprint);
    $('#studioExportBlueprintsBtn').on('click', exportBlueprintBundle);
    $('#studioImportBlueprintsBtn').on('click', openBlueprintImportModal);
    $('#blueprintImportFile').on('change', loadBlueprintImportFile);
    $('#blueprintImportText').on('input', function () {
        $('#blueprintImportAlert').addClass('d-none').empty();
    });
    $('#blueprintImportSubmitBtn').on('click', submitBlueprintImport);
    $('#blueprintImportModal').on('hidden.bs.modal', resetBlueprintImportForm);
    $('#studioCopyBtn').on('click', function () {
        var text = $('#studioPreview').text();
        if (navigator.clipboard && navigator.clipboard.writeText) {
            navigator.clipboard.writeText(text).then(function () {
                showToast('Blueprint JSON copied');
            }, function () {
                showToast('Could not copy to clipboard', true);
            });
        } else {
            showToast('Clipboard is not available in this browser', true);
        }
    });

    // AI modal
    $('.ai-example').on('click', function () {
        $('#aiPrompt').val(String($(this).attr('data-prompt') || '')).trigger('focus');
    });
    $('#aiGenerateBtn').on('click', generateBlueprintFromPrompt);

    // Administration: Users & Roles
    $('#accessNewUserBtn').on('click', function () {
        openUserModal('create', null);
    });
    $('#accessUsersRefreshBtn').on('click', function () {
        accessLoadUsersOnly(true);
    });
    $('#accessUserSearch').on('input', function () {
        var acc = accessEnsure();
        acc.search = String($(this).val() || '');
        accessRenderUsers();
    });
    $('#accessTabs button[data-bs-toggle="tab"]').on('shown.bs.tab', function (event) {
        var acc = accessEnsure();
        acc.tab = String($(event.target).attr('data-bs-target') || '') === '#accessMatrixPane' ? 'matrix' : 'users';
    });
    $('#accessUsersBody').on('click', '[data-user-action]', function () {
        var user = findAccessUser($(this).closest('tr').attr('data-user-id'));
        if (!user) {
            return;
        }
        var action = $(this).attr('data-user-action');
        if (action === 'edit') {
            openUserModal('edit', user);
        } else if (action === 'reset-password') {
            openResetPasswordModal(user);
        } else if (action === 'toggle-active') {
            accessToggleUserActive(user);
        } else if (action === 'delete') {
            clearAccessAlert('#accessUsersAlert');
            openAccessConfirm({ kind: 'delete-user', user: user });
        }
    });
    $('#userForm').on('submit', function (event) {
        event.preventDefault();
        accessSubmitUserForm();
    });
    $('#resetPasswordForm').on('submit', function (event) {
        event.preventDefault();
        accessSubmitResetPassword();
    });
    $('#resetPasswordModal').on('hidden.bs.modal', function () {
        if (state.access) {
            state.access.pendingResetUser = null;
        }
    });
    $('#roleForm').on('submit', function (event) {
        event.preventDefault();
        accessSubmitRoleForm();
    });
    $('#accessNewRoleBtn').on('click', function () {
        openRoleModal(null);
    });
    $('#accessRolesList').on('click', '[data-role-action]', function () {
        var acc = accessEnsure();
        var action = $(this).attr('data-role-action');
        var code = String($(this).attr('data-role-code') || '');
        var role = null;
        acc.roles.forEach(function (item) {
            if (item.roleCode === code) {
                role = item;
            }
        });
        if (!role) {
            return;
        }
        if (action === 'rename') {
            openRoleModal(role);
        } else if (action === 'delete') {
            clearAccessAlert('#accessRolesAlert');
            openAccessConfirm({ kind: 'delete-role', role: role });
        }
    });
    $('#permRoleSelect').on('change', function () {
        var acc = accessEnsure();
        var next = String($(this).val() || '');
        if (next === acc.selectedRole) {
            return;
        }
        if (acc.dirty && !window.confirm('You have unsaved permission changes. Discard them and switch role?')) {
            $(this).val(acc.selectedRole);
            return;
        }
        accessSelectRole(next);
    });
    $('#permMatrixBody').on('change', '.perm-check', function () {
        var acc = accessEnsure();
        if (!accessMatrixEditable()) {
            return;
        }
        var $box = $(this);
        var moduleName = String($box.closest('tr').attr('data-module') || '');
        var permKey = String($box.attr('data-perm') || '');
        if (!moduleName || !acc.draft || !acc.draft[moduleName] || PERMISSION_KEYS.indexOf(permKey) < 0) {
            return;
        }
        acc.draft[moduleName][permKey] = $box.prop('checked');
        acc.dirty = accessDraftDirty();
        accessSyncMatrixButtons();
    });
    $('#permResetBtn').on('click', function () {
        var acc = accessEnsure();
        if (!accessMatrixEditable() || !acc.dirty) {
            return;
        }
        accessResetDraft();
        accessRenderMatrix();
    });
    $('#permSaveBtn').on('click', accessSavePermissions);
    $('#accessConfirmBtn').on('click', runAccessConfirm);
    $('#accessConfirmModal').on('hidden.bs.modal', function () {
        if (state.access) {
            state.access.confirm = null;
        }
    });

    // Authentication
    $('#loginForm').on('submit', function (event) {
        event.preventDefault();
        submitLogin();
    });
    $('#logoutBtn').on('click', function () {
        signOut('You have been signed out.');
    });

    // Boot: reuse a usable JWT from localStorage, otherwise show the sign-in screen.
    initAuth();
    window.setInterval(function () {
        if (!document.hidden && state.auth.user) {
            refreshApiStatus();
        }
    }, 30000);
});
