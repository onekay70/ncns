/* Administration: users, roles and the module permission matrix. */

import {
    $,
    el,
    EMAIL_RE,
    formatDateTime,
    initialOf,
    modalFor,
    PERMISSION_FLAGS,
    ROLE_CODE_RE,
    state,
    USERNAME_RE,
} from './core.js';
import { applyPermissionUI, can, renderUserChip } from './auth.js';
import { apiAjax, fillAlert, problemFromXhr, showToast } from './api.js';
import { markActiveSidebar, setTopbar } from './main.js';

/* ---------------------------------------------------------------------
 * Administration: users, roles and the module permission matrix
 * ------------------------------------------------------------------- */
export function accessEnsure() {
    if (!state.access) {
        state.access = {
            loaded: false,
            usersLoaded: false,
            users: [],
            roles: [],
            modules: [],
            grants: {},
            selectedRole: '',
            draft: null,
            dirty: false,
            search: '',
            tab: 'users',
            editingUser: null,
            pendingResetUser: null,
            editingRole: null,
            confirm: null
        };
    }
    return state.access;
}

export function clearAccessAlert(selector) {
    $(selector).addClass('d-none').empty().removeClass('alert-danger alert-success alert-info alert-warning');
}

export function fillAccessAlert(selector, problem) {
    fillAlert($(selector).removeClass('d-none'), { kind: 'danger', text: problem.title || 'Request failed' }, problem.messages || []);
}

export function accessErrorsAlert(selector, errors) {
    fillAlert($(selector).removeClass('d-none'), { kind: 'danger', text: 'Please fix the following' }, errors);
}

export function clearAccessDom() {
    $('#accessUsersBody, #accessRolesList, #permMatrixBody, #permRoleSelect, #userRolesList').empty();
    $('#accessUsersCount, #accessRoleCount').text('0');
    $('#accessUserSearch').val('');
    $('#accessUsersAlert, #accessMatrixAlert, #accessRolesAlert, #accessUsersEmpty, #permMatrixEmpty, #userFormAlert, #resetPasswordAlert, #roleFormAlert, #accessConfirmAlert, #permDirtyNote')
        .addClass('d-none');
    $('#accessUsersAlert, #accessMatrixAlert, #accessRolesAlert, #userFormAlert, #resetPasswordAlert, #roleFormAlert, #accessConfirmAlert')
        .empty();
    $('#accessUsersTableWrap, #permMatrixWrap').removeClass('d-none');
    $('#permRoleHint').text('');
    $('#permSaveBtn').prop('disabled', true).removeClass('is-dirty');
    $('#permResetBtn').prop('disabled', true);
    $('#userSaveBtn, #resetPasswordSaveBtn, #roleSaveBtn, #accessConfirmBtn').prop('disabled', false);
    $('#accessConfirmBtn').removeClass('btn-ink').addClass('btn-danger-soft');
}

export function accessRefresh() {
    var acc = accessEnsure();
    accessLoad(!!acc.dirty, true);
}

export function showAccessView() {
    var acc = accessEnsure();
    $('#view-access').removeClass('d-none');
    setTopbar('Administration', 'Users & Roles');
    markActiveSidebar({ view: 'access' });
    var tabSelector = acc.tab === 'matrix' ? '#accessMatrixTab' : '#accessUsersTab';
    if (window.bootstrap && bootstrap.Tab) {
        var tabButton = document.querySelector(tabSelector);
        if (tabButton) {
            bootstrap.Tab.getOrCreateInstance(tabButton).show();
        }
    }
    if (!acc.loaded) {
        accessRenderUsers();
        accessRenderRoles();
        accessRenderMatrix();
    }
    accessLoad(!!acc.dirty, false);
}

export function accessLoad(preserveDraft, notify) {
    var acc = accessEnsure();
    apiAjax({ url: '/api/sys/users', method: 'GET', cache: false })
        .done(function (list) {
            if (!state.auth.user || state.access !== acc) {
                return;
            }
            acc.users = Array.isArray(list) ? list : [];
            acc.usersLoaded = true;
            clearAccessAlert('#accessUsersAlert');
            accessRenderUsers();
        })
        .fail(function (xhr) {
            if (!state.auth.user || state.access !== acc) {
                return;
            }
            acc.usersLoaded = true;
            if (xhr && xhr.status !== 401) {
                fillAccessAlert('#accessUsersAlert', problemFromXhr(xhr));
                accessRenderUsers();
            }
        });
    apiAjax({ url: '/api/sys/permissions', method: 'GET', cache: false })
        .done(function (data) {
            if (!state.auth.user || state.access !== acc) {
                return;
            }
            applyAccessMatrixData(acc, data, preserveDraft);
            accessRenderRoles();
            accessRenderMatrix();
            if (!acc.usersLoaded) {
                accessRenderUsers();
            }
            if (notify) {
                showToast('Users & roles refreshed');
            }
        })
        .fail(function (xhr) {
            if (!state.auth.user || state.access !== acc) {
                return;
            }
            if (xhr && xhr.status !== 401) {
                fillAccessAlert('#accessMatrixAlert', problemFromXhr(xhr));
                accessRenderRoles();
                accessRenderMatrix();
            }
        });
}

export function accessLoadUsersOnly(notify) {
    var acc = accessEnsure();
    apiAjax({ url: '/api/sys/users', method: 'GET', cache: false })
        .done(function (list) {
            if (!state.auth.user || state.access !== acc) {
                return;
            }
            acc.users = Array.isArray(list) ? list : [];
            acc.usersLoaded = true;
            clearAccessAlert('#accessUsersAlert');
            accessRenderUsers();
            if (notify) {
                showToast('Users refreshed');
            }
        })
        .fail(function (xhr) {
            if (xhr && xhr.status !== 401 && state.access === acc) {
                fillAccessAlert('#accessUsersAlert', problemFromXhr(xhr));
            }
        });
}

export function applyAccessMatrixData(acc, data, preserveDraft) {
    acc.roles = Array.isArray(data && data.roles) ? data.roles : [];
    acc.modules = Array.isArray(data && data.modules) ? data.modules : [];
    acc.grants = data && data.grants && typeof data.grants === 'object' ? data.grants : {};
    acc.loaded = true;
    var codes = acc.roles.map(function (role) { return role.roleCode; });
    if (!acc.selectedRole || codes.indexOf(acc.selectedRole) < 0) {
        acc.selectedRole = codes.indexOf('MAKER') >= 0 ? 'MAKER' : (codes.length ? codes[0] : '');
        preserveDraft = false;
    }
    if (!preserveDraft || !acc.dirty || !acc.draft) {
        accessResetDraft();
    }
    clearAccessAlert('#accessMatrixAlert');
}

export function accessResetDraft() {
    var acc = accessEnsure();
    var stored = acc.grants && acc.grants[acc.selectedRole] && typeof acc.grants[acc.selectedRole] === 'object'
        ? acc.grants[acc.selectedRole]
        : {};
    var draft = {};
    acc.modules.forEach(function (module) {
        var grant = stored[module.moduleName] || {};
        draft[module.moduleName] = {
            canCreate: !!grant.canCreate,
            canRead: !!grant.canRead,
            canUpdate: !!grant.canUpdate,
            canDelete: !!grant.canDelete
        };
    });
    acc.draft = draft;
    acc.dirty = false;
}

export function accessDraftDirty() {
    var acc = accessEnsure();
    var stored = acc.grants && acc.grants[acc.selectedRole] && typeof acc.grants[acc.selectedRole] === 'object'
        ? acc.grants[acc.selectedRole]
        : {};
    for (var i = 0; i < acc.modules.length; i += 1) {
        var name = acc.modules[i].moduleName;
        var saved = stored[name] || {};
        var draft = acc.draft && acc.draft[name] ? acc.draft[name] : {};
        if (!!saved.canCreate !== !!draft.canCreate
            || !!saved.canRead !== !!draft.canRead
            || !!saved.canUpdate !== !!draft.canUpdate
            || !!saved.canDelete !== !!draft.canDelete) {
            return true;
        }
    }
    return false;
}

export function accessMatrixEditable() {
    var acc = state.access;
    return !!(acc && acc.loaded && acc.selectedRole && acc.selectedRole !== 'SUPER_ADMIN' && acc.modules.length);
}

export function accessSyncMatrixButtons() {
    var acc = state.access;
    var editable = accessMatrixEditable();
    var dirty = !!(acc && acc.dirty);
    $('#permSaveBtn').prop('disabled', !editable || !dirty).toggleClass('is-dirty', editable && dirty);
    $('#permResetBtn').prop('disabled', !editable || !dirty);
    $('#permDirtyNote').toggleClass('d-none', !(editable && dirty));
    $('#permRoleSelect').prop('disabled', !(acc && acc.roles && acc.roles.length));
}

export function accessSelectRole(roleCode) {
    var acc = accessEnsure();
    if (acc.selectedRole === roleCode) {
        return;
    }
    acc.selectedRole = roleCode || '';
    accessResetDraft();
    clearAccessAlert('#accessMatrixAlert');
    accessRenderMatrix();
}

export function accessRenderMatrix() {
    var acc = accessEnsure();
    var $select = $('#permRoleSelect').empty();
    acc.roles.forEach(function (role) {
        $select.append(el('option').val(role.roleCode).text(role.roleCode + ' — ' + (role.roleName || '')));
    });
    $select.val(acc.selectedRole);

    var isSuper = acc.selectedRole === 'SUPER_ADMIN';
    var hasModules = acc.modules.length > 0;
    var hint;
    if (!acc.loaded) {
        hint = 'Loading roles and modules…';
    } else if (!acc.roles.length) {
        hint = 'No roles exist yet. Create one below.';
    } else if (isSuper) {
        hint = 'SUPER_ADMIN bypasses module permissions — every module is always allowed for this role, so this matrix is read-only.';
    } else if (!hasModules) {
        hint = 'No modules are deployed yet, so there is nothing to grant for ' + acc.selectedRole + '.';
    } else {
        hint = 'Toggle Create, Read, Update and Delete per module, then click Save permissions. Rows with all four boxes unchecked are removed from _sys_module_permissions.';
    }
    $('#permRoleHint').text(hint);
    $('#permMatrixWrap').toggleClass('d-none', !acc.loaded || !hasModules || !acc.roles.length);
    $('#permMatrixEmpty').toggleClass('d-none', !acc.loaded || hasModules);

    var $body = $('#permMatrixBody').empty();
    if (acc.loaded && hasModules) {
        acc.modules.forEach(function (module) {
            var draft = (!isSuper && acc.draft && acc.draft[module.moduleName]) ? acc.draft[module.moduleName] : {};
            var $tr = el('tr').attr('data-module', module.moduleName);
            var $moduleCell = el('td', 'perm-module-cell');
            $moduleCell.append(el('span', 'perm-module-label').text(module.label || module.moduleName));
            $moduleCell.append(el('code', 'perm-module-name').text(module.moduleName));
            $tr.append($moduleCell);
            PERMISSION_FLAGS.forEach(function (flag) {
                var $td = el('td', 'perm-toggle-cell');
                var $wrap = el('div', 'perm-check-wrap');
                var $box = el('input', 'form-check-input perm-check')
                    .attr('type', 'checkbox')
                    .attr('data-perm', flag.key)
                    .attr('aria-label', flag.label + ' on ' + (module.label || module.moduleName))
                    .prop('checked', isSuper ? true : !!draft[flag.key])
                    .prop('disabled', isSuper);
                $wrap.append($box);
                $td.append($wrap);
                $tr.append($td);
            });
            $body.append($tr);
        });
    }
    accessSyncMatrixButtons();
}

export function accessRenderRoles() {
    var acc = accessEnsure();
    $('#accessRoleCount').text(String(acc.roles.length));
    var $list = $('#accessRolesList').empty();
    if (!acc.loaded && !acc.roles.length) {
        $list.append(el('div', 'access-roles-note').text('Loading roles…'));
        return;
    }
    acc.roles.forEach(function (role) {
        var isSuper = role.roleCode === 'SUPER_ADMIN';
        var $row = el('div', 'access-role-row').attr('data-role', role.roleCode);
        var $main = el('div', 'access-role-main');
        $main.append(el('code', 'access-role-code').text(role.roleCode));
        $main.append(el('span', 'access-role-name').text(role.roleName || ''));
        if (isSuper) {
            $main.append(el('span', 'badge-soft is-lime').text('Built-in'));
        }
        $row.append($main);
        $row.append(el('span', 'access-role-users').text(role.userCount === 1 ? '1 user' : role.userCount + ' users'));
        var $actions = el('div', 'access-role-actions');
        var $rename = el('button', 'btn-row')
            .attr('type', 'button')
            .attr('data-role-action', 'rename')
            .attr('data-role-code', role.roleCode)
            .text('Rename');
        var $delete = el('button', 'btn-row is-danger')
            .attr('type', 'button')
            .attr('data-role-action', 'delete')
            .attr('data-role-code', role.roleCode)
            .text('Delete');
        if (isSuper) {
            $delete.prop('disabled', true).attr('title', 'The built-in SUPER_ADMIN role cannot be deleted.');
        } else if (role.userCount > 0) {
            $delete.prop('disabled', true).attr('title', 'Remove this role from its ' + role.userCount + ' user(s) first.');
        }
        $actions.append($rename).append($delete);
        $row.append($actions);
        $list.append($row);
    });
}

export function accessRenderUsers() {
    var acc = accessEnsure();
    var term = String(acc.search || '').trim().toLowerCase();
    var selfId = state.auth.user ? String(state.auth.user.id) : '';
    $('#accessUsersCount').text(String(acc.users.length));
    var visible = acc.users.filter(function (user) {
        if (!term) {
            return true;
        }
        var haystack = [user.username, user.fullName, user.email].concat(user.roles || []).join(' ').toLowerCase();
        return haystack.indexOf(term) >= 0;
    });
    var $body = $('#accessUsersBody').empty();
    if (!visible.length) {
        $('#accessUsersTableWrap').addClass('d-none');
        $('#accessUsersEmpty').removeClass('d-none');
        if (!acc.usersLoaded) {
            $('#accessUsersEmptyTitle').text('Loading users…');
            $('#accessUsersEmptyText').text('Fetching accounts from the server.');
        } else if (acc.users.length) {
            $('#accessUsersEmptyTitle').text('No matching users');
            $('#accessUsersEmptyText').text('Clear or change the search text to see other accounts.');
        } else {
            $('#accessUsersEmptyTitle').text('No users yet');
            $('#accessUsersEmptyText').text('Create the first workspace account.');
        }
        return;
    }
    $('#accessUsersTableWrap').removeClass('d-none');
    $('#accessUsersEmpty').addClass('d-none');
    visible.forEach(function (user) {
        var isSelf = String(user.id) === selfId;
        var $tr = el('tr').attr('data-user-id', user.id);

        var $userTd = el('td');
        var $cell = el('div', 'user-cell');
        $cell.append(el('span', 'user-cell-avatar').text(initialOf(user.fullName || user.username)));
        var $copy = el('div', 'user-cell-copy');
        var $name = el('div', 'user-cell-name');
        $name.append(el('strong').text(user.username));
        if (isSelf) {
            $name.append(el('span', 'badge-soft is-lime you-badge').text('You'));
        }
        $copy.append($name);
        $copy.append(el('span', 'user-cell-sub').text(user.fullName || 'No full name'));
        $cell.append($copy);
        $userTd.append($cell);
        $tr.append($userTd);

        var $emailTd = el('td');
        if (user.email) {
            $emailTd.append(el('span', 'access-email-cell').text(user.email));
        } else {
            $emailTd.append(el('span', 'cell-muted').text('—'));
        }
        $tr.append($emailTd);

        var $rolesTd = el('td');
        var roles = Array.isArray(user.roles) ? user.roles : [];
        if (roles.length) {
            var $chips = el('div', 'role-chips');
            roles.forEach(function (code) {
                $chips.append(el('span', 'role-chip' + (code === 'SUPER_ADMIN' ? ' is-super' : '')).text(code));
            });
            $rolesTd.append($chips);
        } else {
            $rolesTd.append(el('span', 'cell-muted small').text('No roles'));
        }
        $tr.append($rolesTd);

        var $statusTd = el('td');
        $statusTd.append(el('span', 'status-pill ' + (user.active ? 'is-active' : 'is-inactive')).text(user.active ? 'Active' : 'Inactive'));
        $tr.append($statusTd);

        $tr.append(el('td', 'access-created-cell').text(formatDateTime(user.createdAt)));

        var $actionsTd = el('td', 'col-actions');
        var $actions = el('div', 'row-actions access-user-actions');
        var $edit = el('button', 'btn-row').attr('type', 'button').attr('data-user-action', 'edit').text('Edit');
        var $reset = el('button', 'btn-row').attr('type', 'button').attr('data-user-action', 'reset-password').text('Reset password');
        var $toggle = el('button', 'btn-row' + (user.active ? '' : ' is-activate'))
            .attr('type', 'button')
            .attr('data-user-action', 'toggle-active')
            .text(user.active ? 'Deactivate' : 'Activate');
        var $delete = el('button', 'btn-row is-danger').attr('type', 'button').attr('data-user-action', 'delete').text('Delete');
        if (isSelf && user.active) {
            $toggle.prop('disabled', true).attr('title', 'You cannot deactivate your own account.');
        }
        if (isSelf) {
            $delete.prop('disabled', true).attr('title', 'You cannot delete your own account.');
        }
        $actions.append($edit).append($reset).append($toggle).append($delete);
        $actionsTd.append($actions);
        $tr.append($actionsTd);
        $body.append($tr);
    });
}

export function findAccessUser(id) {
    var acc = state.access;
    if (!acc) {
        return null;
    }
    var found = null;
    acc.users.forEach(function (user) {
        if (String(user.id) === String(id)) {
            found = user;
        }
    });
    return found;
}

export function openUserModal(mode, user) {
    var acc = accessEnsure();
    var editing = mode === 'edit' && !!user;
    acc.editingUser = editing ? user : null;
    var selfId = state.auth.user ? String(state.auth.user.id) : '';
    var isSelf = editing && String(user.id) === selfId;
    if ($('#userForm')[0]) {
        $('#userForm')[0].reset();
    }
    clearAccessAlert('#userFormAlert');
    $('#userModalKicker').text(editing ? 'Edit user' : 'New user');
    $('#userModalTitle').text(editing ? 'Edit ' + user.username : 'Create user');
    $('#userSaveBtn').text(editing ? 'Save changes' : 'Create user').prop('disabled', false);
    $('#userUsernameInput').val(editing ? user.username : '').prop('disabled', editing);
    $('#userUsernameHint').text(editing ? 'Usernames cannot be changed.' : 'Letters, digits, dots, underscores or hyphens.');
    $('#userPasswordRow').toggleClass('d-none', editing);
    $('#userFullNameInput').val(editing ? (user.fullName || '') : '');
    $('#userEmailInput').val(editing ? (user.email || '') : '');
    $('#userActiveInput').prop('checked', editing ? !!user.active : true).prop('disabled', isSelf && !!user.active);
    $('#userActiveHint').text(isSelf
        ? 'You cannot deactivate your own account.'
        : 'Inactive users cannot sign in and their existing sessions stop working.');
    var $list = $('#userRolesList').empty();
    var selected = editing && Array.isArray(user.roles) ? user.roles : [];
    acc.roles.forEach(function (role) {
        var isSuper = role.roleCode === 'SUPER_ADMIN';
        var $pick = el('label', 'form-check role-pick');
        var $box = el('input', 'form-check-input')
            .attr('type', 'checkbox')
            .val(role.roleCode)
            .prop('checked', selected.indexOf(role.roleCode) >= 0);
        if (isSelf && isSuper) {
            $box.prop('checked', true).prop('disabled', true);
            $pick.attr('title', 'You cannot remove the SUPER_ADMIN role from your own account.');
        }
        $pick.append($box);
        var $text = el('span', 'role-pick-text');
        $text.append(el('strong').text(role.roleCode));
        $text.append(el('small').text(role.roleName || ''));
        $pick.append($text);
        $list.append($pick);
    });
    $('#userRolesEmpty').toggleClass('d-none', acc.roles.length > 0);
    modalFor($('#userModal')[0]).show();
    $('#userModal').one('shown.bs.modal', function () {
        if (editing) {
            $('#userFullNameInput').trigger('focus');
        } else {
            $('#userUsernameInput').trigger('focus');
        }
    });
}

export function refreshOwnProfile() {
    apiAjax({ url: '/api/auth/me', method: 'GET', cache: false }).done(function (user) {
        if (!user || !state.auth.user) {
            return;
        }
        state.auth.user = {
            id: user.id,
            username: user.username,
            fullName: user.fullName || '',
            email: user.email || '',
            roles: Array.isArray(user.roles) ? user.roles.slice() : [],
            superAdmin: !!user.superAdmin
        };
        state.auth.permissions = user.permissions && typeof user.permissions === 'object' ? user.permissions : {};
        renderUserChip();
        applyPermissionUI();
    });
}

export function accessSubmitUserForm() {
    var acc = accessEnsure();
    var editing = acc.editingUser;
    var username = String($('#userUsernameInput').val() || '').trim();
    var password = String($('#userPasswordInput').val() || '');
    var fullName = String($('#userFullNameInput').val() || '').trim();
    var email = String($('#userEmailInput').val() || '').trim();
    var active = $('#userActiveInput').prop('checked');
    var roles = [];
    $('#userRolesList input[type="checkbox"]:checked').each(function () {
        roles.push(String($(this).val()));
    });
    var errors = [];
    if (!editing) {
        if (!username) {
            errors.push('Username is required.');
        } else if (!USERNAME_RE.test(username)) {
            errors.push('Username must start with a letter or digit and contain only letters, digits, dots, underscores or hyphens (max 64 characters).');
        }
        if (!password) {
            errors.push('Password is required.');
        } else if (password.length < 8) {
            errors.push('Password must be at least 8 characters.');
        }
    }
    if (fullName.length > 160) {
        errors.push('Full name must be at most 160 characters.');
    }
    if (email && !EMAIL_RE.test(email)) {
        errors.push('Email must be a valid email address.');
    }
    if (errors.length) {
        accessErrorsAlert('#userFormAlert', errors);
        return;
    }
    clearAccessAlert('#userFormAlert');
    var payload = editing
        ? { fullName: fullName, email: email, active: active, roles: roles }
        : { username: username, password: password, fullName: fullName, email: email, active: active, roles: roles };
    var $btn = $('#userSaveBtn').prop('disabled', true);
    var request = editing
        ? apiAjax({ url: '/api/sys/users/' + encodeURIComponent(editing.id), method: 'PUT', contentType: 'application/json', data: JSON.stringify(payload) })
        : apiAjax({ url: '/api/sys/users', method: 'POST', contentType: 'application/json', data: JSON.stringify(payload) });
    request.done(function (saved) {
        var selfEdited = editing && state.auth.user && String(editing.id) === String(state.auth.user.id);
        modalFor($('#userModal')[0]).hide();
        showToast(editing ? 'User "' + saved.username + '" updated' : 'User "' + saved.username + '" created');
        if (selfEdited) {
            refreshOwnProfile();
        }
        if (state.access) {
            accessLoad(!!state.access.dirty, false);
        }
    }).fail(function (xhr) {
        if (xhr && xhr.status !== 401) {
            var problem = problemFromXhr(xhr);
            fillAlert($('#userFormAlert').removeClass('d-none'), { kind: 'danger', text: problem.title }, problem.messages);
        }
    }).always(function () {
        $btn.prop('disabled', false);
    });
}

export function accessToggleUserActive(user) {
    if (!user) {
        return;
    }
    if (user.active) {
        openAccessConfirm({ kind: 'deactivate-user', user: user });
        return;
    }
    clearAccessAlert('#accessUsersAlert');
    apiAjax({
        url: '/api/sys/users/' + encodeURIComponent(user.id) + '/status',
        method: 'PATCH',
        contentType: 'application/json',
        data: JSON.stringify({ active: true })
    }).done(function (saved) {
        showToast('User "' + saved.username + '" activated');
        if (state.access) {
            accessLoad(!!state.access.dirty, false);
        }
    }).fail(function (xhr) {
        if (xhr && xhr.status !== 401) {
            fillAccessAlert('#accessUsersAlert', problemFromXhr(xhr));
        }
    });
}

export function openResetPasswordModal(user) {
    var acc = accessEnsure();
    acc.pendingResetUser = user;
    clearAccessAlert('#resetPasswordAlert');
    if ($('#resetPasswordForm')[0]) {
        $('#resetPasswordForm')[0].reset();
    }
    $('#resetPasswordUser').text(user.username);
    $('#resetPasswordSaveBtn').prop('disabled', false);
    modalFor($('#resetPasswordModal')[0]).show();
    $('#resetPasswordModal').one('shown.bs.modal', function () {
        $('#resetPasswordInput').trigger('focus');
    });
}

export function accessSubmitResetPassword() {
    var acc = accessEnsure();
    var user = acc.pendingResetUser;
    if (!user) {
        return;
    }
    var password = String($('#resetPasswordInput').val() || '');
    var confirmation = String($('#resetPasswordConfirm').val() || '');
    var errors = [];
    if (!password) {
        errors.push('New password is required.');
    } else if (password.length < 8) {
        errors.push('Password must be at least 8 characters.');
    }
    if (password !== confirmation) {
        errors.push('The password confirmation does not match.');
    }
    if (errors.length) {
        accessErrorsAlert('#resetPasswordAlert', errors);
        return;
    }
    clearAccessAlert('#resetPasswordAlert');
    var $btn = $('#resetPasswordSaveBtn').prop('disabled', true);
    apiAjax({
        url: '/api/sys/users/' + encodeURIComponent(user.id) + '/reset-password',
        method: 'POST',
        contentType: 'application/json',
        data: JSON.stringify({ password: password }),
        dataType: 'text'
    }).done(function () {
        modalFor($('#resetPasswordModal')[0]).hide();
        showToast('Password reset for "' + user.username + '"');
    }).fail(function (xhr) {
        if (xhr && xhr.status !== 401) {
            var problem = problemFromXhr(xhr);
            fillAlert($('#resetPasswordAlert').removeClass('d-none'), { kind: 'danger', text: problem.title }, problem.messages);
        }
    }).always(function () {
        $btn.prop('disabled', false);
    });
}

export function openRoleModal(role) {
    var acc = accessEnsure();
    acc.editingRole = role || null;
    clearAccessAlert('#roleFormAlert');
    if ($('#roleForm')[0]) {
        $('#roleForm')[0].reset();
    }
    $('#roleModalKicker').text(role ? 'Rename role' : 'New role');
    $('#roleModalTitle').text(role ? 'Rename ' + role.roleCode : 'Create role');
    $('#roleSaveBtn').text(role ? 'Save changes' : 'Create role').prop('disabled', false);
    $('#roleCodeInput').val(role ? role.roleCode : '').prop('disabled', !!role);
    $('#roleCodeHint').text(role
        ? 'Role codes cannot be changed; create a new role instead.'
        : 'Letters, digits and underscores; starts with a letter. Cannot be changed later.');
    $('#roleNameInput').val(role ? (role.roleName || '') : '');
    modalFor($('#roleModal')[0]).show();
    $('#roleModal').one('shown.bs.modal', function () {
        if (role) {
            $('#roleNameInput').trigger('focus');
        } else {
            $('#roleCodeInput').trigger('focus');
        }
    });
}

export function accessSubmitRoleForm() {
    var acc = accessEnsure();
    var editing = acc.editingRole;
    var roleCode = String($('#roleCodeInput').val() || '').trim();
    var roleName = String($('#roleNameInput').val() || '').trim();
    var errors = [];
    if (!editing) {
        if (!roleCode) {
            errors.push('Role code is required.');
        } else if (!ROLE_CODE_RE.test(roleCode)) {
            errors.push('Role code must start with a letter and contain only letters, digits or underscores (max 64 characters).');
        }
    }
    if (!roleName) {
        errors.push('Role name is required.');
    } else if (roleName.length > 160) {
        errors.push('Role name must be at most 160 characters.');
    }
    if (errors.length) {
        accessErrorsAlert('#roleFormAlert', errors);
        return;
    }
    clearAccessAlert('#roleFormAlert');
    var $btn = $('#roleSaveBtn').prop('disabled', true);
    var request = editing
        ? apiAjax({ url: '/api/sys/roles/' + encodeURIComponent(editing.roleCode), method: 'PUT', contentType: 'application/json', data: JSON.stringify({ roleName: roleName }) })
        : apiAjax({ url: '/api/sys/roles', method: 'POST', contentType: 'application/json', data: JSON.stringify({ roleCode: roleCode, roleName: roleName }) });
    request.done(function (saved) {
        modalFor($('#roleModal')[0]).hide();
        showToast(editing ? 'Role "' + saved.roleCode + '" renamed' : 'Role "' + saved.roleCode + '" created');
        var preserve = !!acc.dirty && editing;
        if (!editing) {
            acc.selectedRole = saved.roleCode;
            acc.dirty = false;
        }
        accessLoad(preserve, false);
        accessLoadUsersOnly(false);
    }).fail(function (xhr) {
        if (xhr && xhr.status !== 401) {
            var problem = problemFromXhr(xhr);
            fillAlert($('#roleFormAlert').removeClass('d-none'), { kind: 'danger', text: problem.title }, problem.messages);
        }
    }).always(function () {
        $btn.prop('disabled', false);
    });
}

export function openAccessConfirm(spec) {
    var acc = accessEnsure();
    acc.confirm = spec;
    clearAccessAlert('#accessConfirmAlert');
    var title = 'Confirm';
    var text = '';
    var hint = '';
    var button = 'Confirm';
    if (spec.kind === 'deactivate-user') {
        title = 'Deactivate user';
        text = 'Deactivate "' + spec.user.username + '"?';
        hint = 'The account keeps its roles and data, but the user cannot sign in and existing sessions stop working immediately. You can activate it again at any time.';
        button = 'Deactivate user';
    } else if (spec.kind === 'delete-user') {
        title = 'Delete user';
        text = 'Delete "' + spec.user.username + '"?';
        hint = 'The account and its role assignments are removed permanently. Records created by this user are kept.';
        button = 'Delete user';
    } else if (spec.kind === 'delete-role') {
        title = 'Delete role';
        text = 'Delete role "' + spec.role.roleCode + '"?';
        hint = 'Its module permission rows are removed permanently. Only roles that are not assigned to any user can be deleted.';
        button = 'Delete role';
    }
    $('#accessConfirmKicker').text('Confirm action');
    $('#accessConfirmTitle').text(title);
    $('#accessConfirmText').text(text);
    $('#accessConfirmHint').text(hint);
    var $btn = $('#accessConfirmBtn').text(button).prop('disabled', false);
    modalFor($('#accessConfirmModal')[0]).show();
    $('#accessConfirmModal').one('shown.bs.modal', function () {
        $btn.trigger('focus');
    });
}

export function runAccessConfirm() {
    var acc = accessEnsure();
    var spec = acc.confirm;
    if (!spec) {
        return;
    }
    clearAccessAlert('#accessConfirmAlert');
    var $btn = $('#accessConfirmBtn').prop('disabled', true);
    var request = null;
    if (spec.kind === 'deactivate-user') {
        request = apiAjax({
            url: '/api/sys/users/' + encodeURIComponent(spec.user.id) + '/status',
            method: 'PATCH',
            contentType: 'application/json',
            data: JSON.stringify({ active: false })
        });
    } else if (spec.kind === 'delete-user') {
        request = apiAjax({
            url: '/api/sys/users/' + encodeURIComponent(spec.user.id),
            method: 'DELETE',
            dataType: 'text'
        });
    } else if (spec.kind === 'delete-role') {
        request = apiAjax({
            url: '/api/sys/roles/' + encodeURIComponent(spec.role.roleCode),
            method: 'DELETE',
            dataType: 'text'
        });
    }
    if (!request) {
        $btn.prop('disabled', false);
        return;
    }
    request.done(function () {
        modalFor($('#accessConfirmModal')[0]).hide();
        acc.confirm = null;
        if (spec.kind === 'deactivate-user') {
            showToast('User "' + spec.user.username + '" deactivated');
            if (state.access) {
                accessLoad(!!state.access.dirty, false);
            }
        } else if (spec.kind === 'delete-user') {
            showToast('User "' + spec.user.username + '" deleted');
            if (state.access) {
                accessLoad(!!state.access.dirty, false);
            }
        } else {
            showToast('Role "' + spec.role.roleCode + '" deleted');
            if (state.access) {
                if (state.access.selectedRole === spec.role.roleCode) {
                    state.access.selectedRole = '';
                }
                state.access.dirty = false;
                accessLoad(false, false);
            }
        }
    }).fail(function (xhr) {
        if (xhr && xhr.status !== 401) {
            var problem = problemFromXhr(xhr);
            fillAlert($('#accessConfirmAlert').removeClass('d-none'), { kind: 'danger', text: problem.title }, problem.messages);
        }
    }).always(function () {
        $btn.prop('disabled', false);
    });
}

export function accessSavePermissions() {
    var acc = accessEnsure();
    if (!accessMatrixEditable() || !acc.dirty) {
        return;
    }
    clearAccessAlert('#accessMatrixAlert');
    var roleCode = acc.selectedRole;
    var grants = {};
    acc.modules.forEach(function (module) {
        var draft = acc.draft && acc.draft[module.moduleName] ? acc.draft[module.moduleName] : {};
        grants[module.moduleName] = {
            canCreate: !!draft.canCreate,
            canRead: !!draft.canRead,
            canUpdate: !!draft.canUpdate,
            canDelete: !!draft.canDelete
        };
    });
    $('#permSaveBtn').prop('disabled', true);
    apiAjax({
        url: '/api/sys/permissions/' + encodeURIComponent(roleCode),
        method: 'PUT',
        contentType: 'application/json',
        data: JSON.stringify({ grants: grants })
    }).done(function (saved) {
        if (state.access !== acc) {
            return;
        }
        var stored = saved && saved.grants && typeof saved.grants === 'object' ? saved.grants : {};
        acc.grants[roleCode] = stored;
        accessResetDraft();
        accessRenderMatrix();
        showToast('Permissions saved for ' + roleCode);
    }).fail(function (xhr) {
        if (xhr && xhr.status !== 401 && state.access === acc) {
            fillAccessAlert('#accessMatrixAlert', problemFromXhr(xhr));
        }
    }).always(function () {
        accessSyncMatrixButtons();
    });
}
