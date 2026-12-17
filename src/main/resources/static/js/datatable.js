/* Modules, dashboard, data table, record/delete modals and lookups. */

import { notificationAuditNote } from './workflow.js';
import {
    $,
    DEFAULT_WORKFLOW_STATUS,
    el,
    formatDateTime,
    formatNumber,
    initialOf,
    modalFor,
    state,
    toLocalDateTimeInput,
    trimText,
    UPLOAD_ACCEPT,
    UPLOAD_MAX_BYTES,
} from './core.js';
import {
    can,
    findWorkflowTransition,
    getToken,
    handleUnauthorized,
    isSuperAdmin,
    permissionFor,
    permittedTransitions,
    visibleModules,
    workflowBadge,
    workflowEnabled,
    workflowStatusLabel,
} from './auth.js';
import { apiAjax, fillAlert, problemFromXhr, showToast } from './api.js';
import { markActiveSidebar, setTopbar } from './main.js';

/* ---------------------------------------------------------------------
 * Modules (metadata cache for the UI)
 * ------------------------------------------------------------------- */
export function loadModules(force) {
    if (!force && state.modulesLoaded) {
        renderModulesUI();
        return $.Deferred().resolve(state.modules).promise();
    }
    if (state.modulesRequest) {
        return state.modulesRequest;
    }
    state.modulesRequest = apiAjax({ url: '/api/sys/modules', method: 'GET', cache: false })
        .done(function (list) {
            if (!state.auth.user) {
                return;
            }
            state.modules = Array.isArray(list) ? list : [];
            state.modulesLoaded = true;
            state.modulesByName = {};
            state.modules.forEach(function (module) {
                state.modulesByName[module.moduleName] = module;
            });
            if (force) {
                state.lookups = {};
            }
            renderModulesUI();
        })
        .fail(function (xhr) {
            state.modulesLoaded = false;
            if (!state.auth.user) {
                return;
            }
            var problem = problemFromXhr(xhr);
            showToast(problem.messages[0] || 'Could not load modules.', true);
            renderModulesUI();
        })
        .always(function () {
            state.modulesRequest = null;
        });
    return state.modulesRequest;
}

export function renderModulesUI() {
    renderSidebarModules();
    renderOverview();
    renderStudioModulePickers();
    // The dashboard can arrive before module metadata; re-render so activity entries
    // pick up module labels and data-view links once modules are known.
    if (state.dashboard && state.dashboard.data) {
        renderDashboard();
    }
}

export function renderSidebarModules() {
    var $nav = $('#moduleNav').empty();
    var modules = visibleModules();
    if (!modules.length) {
        var placeholder = state.modulesLoaded
            ? (isSuperAdmin() ? 'No modules yet — open App Studio' : 'No modules are assigned to your roles yet')
            : 'Loading modules…';
        $nav.append(el('div', 'side-placeholder').text(placeholder));
        markActiveSidebar();
        return;
    }
    modules.forEach(function (module) {
        var $link = el('a', 'side-module')
            .attr('href', '#/data/' + encodeURIComponent(module.moduleName))
            .attr('data-module', module.moduleName)
            .attr('title', module.moduleName + ' → ' + module.tableName);
        $link.append(el('span', 'side-module-initial').text(initialOf(module.label || module.moduleName)));
        $link.append(el('span', 'side-module-name').text(module.label || module.moduleName));
        $link.append(el('span', 'side-module-badge').text(String(module.fields ? module.fields.length : 0)));
        $nav.append($link);
    });
    markActiveSidebar();
}

export function renderOverview() {
    var modules = visibleModules();
    var admin = isSuperAdmin();
    var fieldCount = modules.reduce(function (sum, module) {
        return sum + (module.fields ? module.fields.length : 0);
    }, 0);
    var softCount = modules.filter(function (module) {
        return !!module.softDelete;
    }).length;

    $('#statModules').text(state.modulesLoaded ? String(modules.length) : '–');
    $('#statFields').text(state.modulesLoaded ? String(fieldCount) : '–');
    $('#statSoftDelete').text(state.modulesLoaded ? String(softCount) : '–');

    var $grid = $('#overviewModules').empty();
    $('#overviewEmpty').toggleClass('d-none', !state.modulesLoaded || modules.length > 0);
    $('#overviewEmptyAiBtn, #overviewEmptyActions').toggleClass('d-none', !admin);
    $('#overviewEmptyTitle').text(admin ? 'Create your first module' : 'No modules assigned yet');
    $('#overviewEmptyText').text(admin
        ? 'Define fields visually in App Studio, or describe the app you want and let the draft generator start the blueprint for you.'
        : 'Your roles do not grant read access to any module. Ask an administrator to add a permission for your role.');

    modules.forEach(function (module) {
        var fields = module.fields || [];
        var $card = el('article', 'module-card');

        var $head = el('div', 'module-card-head');
        $head.append(el('span', 'module-avatar').text(initialOf(module.label || module.moduleName)));
        var $title = el('div', 'module-card-title');
        $title.append(el('h3').text(module.label || module.moduleName));
        $title.append(el('code').text(module.moduleName));
        $head.append($title);
        $card.append($head);

        var $desc = el('p', 'module-card-desc');
        $desc.append(document.createTextNode(fields.length + ' field' + (fields.length === 1 ? '' : 's') + ' · table '));
        $desc.append(el('code').text(module.tableName));
        $card.append($desc);

        var $chips = el('div', 'field-chips');
        fields.slice(0, 5).forEach(function (field) {
            var $chip = el('span', 'chip');
            $chip.append(el('b').text(field.name));
            $chip.append(document.createTextNode(' ' + field.type));
            $chips.append($chip);
        });
        if (fields.length > 5) {
            $chips.append(el('span', 'chip chip-more').text('+' + (fields.length - 5) + ' more'));
        }
        $card.append($chips);

        var $foot = el('div', 'module-card-foot');
        $foot.append(el('span', 'badge-soft' + (module.softDelete ? ' is-lime' : ''))
            .text(module.softDelete ? 'Soft delete' : 'Hard delete'));
        var $actions = el('div', 'd-flex align-items-center gap-1');
        $actions.append(el('a', 'btn btn-ink btn-sm')
            .attr('href', '#/data/' + encodeURIComponent(module.moduleName))
            .text('Open data'));
        if (admin) {
            $actions.append(el('button', 'btn btn-outline-dark btn-sm')
                .attr('type', 'button')
                .attr('data-studio-module', module.moduleName)
                .text('Edit schema'));
        }
        $foot.append($actions);
        $card.append($foot);

        $grid.append($card);
    });
}

/* ---------------------------------------------------------------------
 * Dashboard home (GET /api/sys/dashboard-stats)
 * ------------------------------------------------------------------- */
export function dashboardState() {
    if (!state.dashboard) {
        state.dashboard = { loaded: false, data: null, error: null, seq: 0 };
    }
    return state.dashboard;
}

export function resetDashboardDom() {
    $('#dashboardAlert').addClass('d-none').empty();
    $('#dashTotalCard, #dashPendingCard').removeClass('is-attention');
    $('#dashTotalRecords, #dashPendingApprovals, #dashModuleCount').text('–');
    $('#dashTotalRecordsNote').text('active records in modules you can read');
    $('#dashPendingApprovalsNote').text('records waiting for a workflow transition');
    $('#dashModuleCountNote').text('modules your roles can open');
    $('#dashboardRecords, #dashboardActivity').empty();
    $('#dashboardModulesMeta, #dashboardActivityMeta').text('');
}

export function loadDashboard() {
    if (!state.auth.user) {
        return;
    }
    var dash = dashboardState();
    dash.seq += 1;
    var seq = dash.seq;
    if (!dash.loaded && !dash.data) {
        renderDashboard();
    }
    apiAjax({ url: '/api/sys/dashboard-stats', method: 'GET', cache: false, timeout: 20000 })
        .done(function (data) {
            if (state.dashboard !== dash || seq !== dash.seq || !state.auth.user) {
                return;
            }
            dash.loaded = true;
            dash.error = null;
            dash.data = data && typeof data === 'object' ? data : {};
            renderDashboard();
        })
        .fail(function (xhr) {
            if (state.dashboard !== dash || seq !== dash.seq || !state.auth.user) {
                return;
            }
            if (xhr && xhr.status === 401) {
                return;
            }
            dash.loaded = false;
            dash.data = null;
            dash.error = problemFromXhr(xhr);
            renderDashboard();
        });
}

export function buildDashboardActivity(entry) {
    var module = state.modulesByName[entry.moduleName] || null;
    var moduleLabel = module ? (module.label || module.moduleName) : String(entry.moduleName || 'Module');
    var $item = el('article', 'audit-entry dashboard-activity-item');
    var $head = el('div', 'audit-entry-head');
    var action = String(entry.action || 'UPDATE').toLowerCase();
    var actionClass = action === 'create' ? 'is-create'
        : action === 'update' ? 'is-update'
        : action === 'delete' ? 'is-delete'
        : action === 'workflow_transition' ? 'is-workflow-transition'
        : action === 'notification' ? 'is-notification' : 'is-update';
    $head.append(el('span', 'audit-badge ' + actionClass)
        .text(String(entry.action || 'UNKNOWN').replace(/_/g, ' ')));
    var $where = el('span', 'dashboard-activity-where');
    if (module && can(module.moduleName, 'canRead')) {
        $where.append(el('a', 'dashboard-module-link')
            .attr('href', '#/data/' + encodeURIComponent(module.moduleName))
            .text(moduleLabel));
    } else {
        $where.append(el('strong').text(moduleLabel));
    }
    $where.append(document.createTextNode(' · record #' + entry.recordId));
    $head.append($where);
    $head.append(el('span', 'audit-time').text(formatDateTime(entry.createdAt)));
    $item.append($head);

    var $meta = el('div', 'audit-meta');
    $meta.append(el('span').text('By ' + (entry.performedBy || 'system')));
    if (entry.ipAddress) {
        $meta.append(el('span').text('IP ' + entry.ipAddress));
    }
    $item.append($meta);

    if (entry.action === 'WORKFLOW_TRANSITION') {
        var oldData = entry.oldData && typeof entry.oldData === 'object' ? entry.oldData : null;
        var newData = entry.newData && typeof entry.newData === 'object' ? entry.newData : null;
        var fromStatus = oldData ? oldData.workflow_status : null;
        var toStatus = newData ? newData.workflow_status : null;
        if (toStatus) {
            var note = 'Workflow: ' + workflowStatusLabel(fromStatus) + ' → ' + workflowStatusLabel(toStatus);
            if (module) {
                var transition = findWorkflowTransition(module, fromStatus, toStatus);
                if (transition) {
                    note = (transition.label || transition.action) + ' (' + transition.action + ') · ' + note;
                }
            }
            $item.append(el('p', 'audit-note').text(note));
        }
    } else if (entry.action === 'NOTIFICATION') {
        $item.append(el('p', 'audit-note').text(notificationAuditNote(entry)));
    } else if (entry.action === 'CREATE') {
        $item.append(el('p', 'audit-note').text('Record created'));
    } else if (entry.action === 'DELETE') {
        $item.append(el('p', 'audit-note').text('Record deleted'));
    }
    return $item;
}

export function renderDashboard() {
    var dash = state.dashboard || { loaded: false, data: null, error: null };
    var data = dash.data;
    var $alert = $('#dashboardAlert').addClass('d-none').empty();
    var $records = $('#dashboardRecords').empty();
    var $activity = $('#dashboardActivity').empty();
    if (dash.error && !data) {
        fillAlert($alert, dash.error.title || 'Could not load dashboard', dash.error.messages || []);
        $('#dashTotalRecords, #dashPendingApprovals, #dashModuleCount').text('–');
        $('#dashTotalCard, #dashPendingCard').removeClass('is-attention');
        $('#dashboardModulesMeta, #dashboardActivityMeta').text('');
        $records.append(el('div', 'dashboard-empty').text('Dashboard figures are unavailable right now.'));
        $activity.append(el('div', 'audit-empty').text('Recent activity could not be loaded.'));
        return;
    }
    if (!data) {
        $('#dashTotalRecords, #dashPendingApprovals, #dashModuleCount').text('–');
        $('#dashboardModulesMeta, #dashboardActivityMeta').text('');
        $records.append(el('div', 'dashboard-empty').text('Loading dashboard…'));
        $activity.append(el('div', 'audit-loading').text('Loading recent activity…'));
        return;
    }

    var modules = Array.isArray(data.modules) ? data.modules : [];
    var activity = Array.isArray(data.recentActivity) ? data.recentActivity : [];
    var totalRecords = Number(data.totalRecords) || 0;
    var pending = Number(data.pendingApprovals) || 0;

    $('#dashTotalRecords').text(formatNumber(totalRecords));
    $('#dashPendingApprovals').text(formatNumber(pending));
    $('#dashModuleCount').text(String(modules.length));
    $('#dashTotalRecordsNote').text(modules.length
        ? 'active records across ' + modules.length + ' accessible module' + (modules.length === 1 ? '' : 's')
        : 'active records in modules you can read');
    $('#dashPendingApprovalsNote').text(pending
        ? pending + ' record' + (pending === 1 ? '' : 's') + ' awaiting a workflow transition'
        : 'no records are waiting for a workflow transition');
    $('#dashModuleCountNote').text(isSuperAdmin()
        ? 'every enabled module is visible to SUPER_ADMIN'
        : 'modules your roles can read');
    $('#dashPendingCard').toggleClass('is-attention', pending > 0);
    $('#dashboardModulesMeta').text(formatNumber(totalRecords) + ' record' + (totalRecords === 1 ? '' : 's'));
    $('#dashboardActivityMeta').text(data.generatedAt ? 'Updated ' + formatDateTime(data.generatedAt) : '');

    if (!modules.length) {
        $records.append(el('div', 'dashboard-empty').text(isSuperAdmin()
            ? 'No modules have been deployed yet. Create one in App Studio.'
            : 'No modules are assigned to your roles yet.'));
    } else {
        var $table = el('table', 'table dashboard-table mb-0');
        var $thead = el('thead');
        var $headRow = el('tr');
        $headRow.append(el('th').text('Module'));
        $headRow.append(el('th', 'text-end').text('Records'));
        $headRow.append(el('th', 'text-end').text('Pending'));
        $thead.append($headRow);
        $table.append($thead);
        var $tbody = el('tbody');
        modules.forEach(function (item) {
            var $tr = el('tr').attr('data-dashboard-module', item.moduleName);
            var $nameCell = el('td');
            $nameCell.append(el('a', 'dashboard-module-link')
                .attr('href', '#/data/' + encodeURIComponent(item.moduleName))
                .text(item.label || item.moduleName));
            $nameCell.append(el('code', 'dashboard-module-key').text(item.moduleName));
            $tr.append($nameCell);
            $tr.append(el('td', 'text-end dashboard-count').text(formatNumber(Number(item.recordCount) || 0)));
            var $pendingCell = el('td', 'text-end');
            if (item.workflowEnabled) {
                var itemPending = Number(item.pendingApprovals) || 0;
                $pendingCell.append(el('span', 'dashboard-pending-pill' + (itemPending ? ' is-pending' : ''))
                    .text(itemPending ? formatNumber(itemPending) : '0'));
            } else {
                $pendingCell.append(el('span', 'cell-muted').text('—'));
            }
            $tr.append($pendingCell);
            $tbody.append($tr);
        });
        $table.append($tbody);
        $records.append($table);
    }

    if (!activity.length) {
        $activity.append(el('div', 'audit-empty')
            .text('No audit activity yet. Record changes and workflow transitions will appear here.'));
    } else {
        activity.forEach(function (entry) {
            $activity.append(buildDashboardActivity(entry));
        });
    }
}

export function renderStudioModulePickers() {
    var $select = $('#studioLoadSelect');
    var current = state.studio && state.studio.isUpdate ? state.studio.moduleName : '';
    $select.empty().append(el('option').attr('value', '').text('Load existing module…'));
    var $list = $('#studioModuleList').empty();
    state.modules.forEach(function (module) {
        $select.append(el('option').attr('value', module.moduleName).text((module.label || module.moduleName) + ' (' + module.moduleName + ')'));
        $list.append(el('option').attr('value', module.moduleName));
    });
    $select.val(current);
}

/* ---------------------------------------------------------------------
 * Data view
 * ------------------------------------------------------------------- */
export function showDataView(moduleName) {
    var module = state.modulesByName[moduleName];
    if (!module || !can(moduleName, 'canRead')) {
        return;
    }
    if (!state.data || state.data.moduleName !== moduleName) {
        state.data = {
            moduleName: moduleName, page: 0, size: 20, sort: 'created_at,desc', q: '',
            rows: [], totalElements: 0, totalPages: 0, seq: 0
        };
        $('#dataSearch').val('');
        $('#dataSize').val('20');
    }
    $('.view').addClass('d-none');
    $('#view-data').removeClass('d-none');
    setTopbar('Module', module.label || module.moduleName);
    renderDataMeta(module);
    markActiveSidebar({ view: 'data', moduleName: moduleName });
    loadDataList();
}

export function renderDataMeta(module) {
    $('#dataEyebrow').text('Module · ' + module.moduleName);
    $('#dataTitle').text(module.label || module.moduleName);
    $('#dataSubtitle').text('Records are validated against _sys_fields metadata before every write, then served from the module table.');
    var $meta = $('#dataMeta').empty();
    $meta.append(el('span', 'badge-soft is-forest').text(module.tableName));
    $meta.append(el('span', 'badge-soft' + (module.softDelete ? ' is-lime' : ''))
        .text(module.softDelete ? 'Soft delete (deleted_at)' : 'Hard delete'));
    $meta.append(el('span', 'badge-soft').text((module.fields ? module.fields.length : 0) + ' fields'));
    if (workflowEnabled(module)) {
        var transitionCount = module.workflow.transitions.length;
        $meta.append(el('span', 'badge-soft is-lime')
            .text('Workflow · ' + workflowStatusLabel(module.workflow.initialStatus || DEFAULT_WORKFLOW_STATUS) + ' initial'));
        $meta.append(el('span', 'badge-soft')
            .text(transitionCount + ' transition' + (transitionCount === 1 ? '' : 's')));
    } else {
        $meta.append(el('span', 'badge-soft').text('No workflow'));
    }
    $meta.append(el('span', 'badge-soft').text('GET /api/data/' + module.moduleName));

    // Action buttons follow the signed-in user's permissions for this module.
    var perms = permissionFor(module.moduleName);
    $('#dataNewBtn').toggleClass('d-none', !perms.canCreate);
    $('#dataEditSchemaBtn').toggleClass('d-none', !isSuperAdmin());
    var canUpdate = !!perms.canUpdate;
    var canDelete = !!perms.canDelete;
    if (!perms.canCreate) {
        $('#dataEmptyText').text(canUpdate || canDelete
            ? 'There are no records in this module yet.'
            : 'There are no records in this module yet, and your role cannot add them.');
    }
}

export function showDataAlert(messages, title) {
    fillAlert($('#dataAlert'), title || null, messages);
}

export function loadDataList() {
    var d = state.data;
    if (!d) {
        return;
    }
    var module = state.modulesByName[d.moduleName];
    if (!module) {
        return;
    }
    if (!can(module.moduleName, 'canRead')) {
        renderDataTable(module);
        showDataAlert(['Your role does not grant read access to this module.'], 'Access denied');
        return;
    }
    d.seq += 1;
    var seq = d.seq;
    $('#dataAlert').addClass('d-none').empty();
    $('#dataRefreshBtn').prop('disabled', true).text('Loading…');
    var params = { page: d.page, size: d.size, sort: d.sort };
    if (d.q) {
        params.q = d.q;
    }
    apiAjax({
        url: '/api/data/' + encodeURIComponent(module.moduleName),
        method: 'GET',
        data: params,
        cache: false
    }).done(function (response) {
        // A 401 hook runs before this handler and resets state.data to null.
        if (state.data !== d || seq !== d.seq) {
            return;
        }
        d.rows = response && Array.isArray(response.content) ? response.content : [];
        d.totalElements = response && typeof response.totalElements === 'number' ? response.totalElements : 0;
        d.totalPages = response && typeof response.totalPages === 'number' ? response.totalPages : 0;
        if (response && typeof response.page === 'number') {
            d.page = response.page;
        }
        renderDataTable(module);
    }).fail(function (xhr) {
        if (state.data !== d || seq !== d.seq) {
            return;
        }
        d.rows = [];
        d.totalElements = 0;
        d.totalPages = 0;
        renderDataTable(module);
        var problem = problemFromXhr(xhr);
        showDataAlert(problem.messages, 'Could not load records');
    }).always(function () {
        if (state.data === d && seq === d.seq) {
            $('#dataRefreshBtn').prop('disabled', false).text('Refresh');
        }
    });
}

export function exportDataCsv() {
    var d = state.data;
    if (!d) {
        return;
    }
    var module = state.modulesByName[d.moduleName];
    if (!module) {
        return;
    }
    if (!can(module.moduleName, 'canRead')) {
        showDataAlert(['Your role does not grant read access to this module.'], 'Access denied');
        return;
    }
    var token = getToken();
    if (!token) {
        handleUnauthorized();
        return;
    }
    var params = new URLSearchParams();
    params.set('format', 'csv');
    if (d.sort) {
        params.set('sort', d.sort);
    }
    if (d.q) {
        params.set('q', d.q);
    }
    var url = '/api/data/' + encodeURIComponent(module.moduleName) + '/export?' + params.toString();
    var $btn = $('#dataExportBtn').prop('disabled', true).text('Exporting…');
    $('#dataAlert').addClass('d-none').empty();
    fetch(url, {
        method: 'GET',
        headers: {
            'Authorization': 'Bearer ' + token,
            'Cache-Control': 'no-cache',
            'Pragma': 'no-cache'
        }
    }).then(function (response) {
        if (response.status === 401) {
            handleUnauthorized();
            return null;
        }
        if (!response.ok) {
            return response.text().then(function (text) {
                var payload = null;
                try {
                    payload = text ? JSON.parse(text) : null;
                } catch (ignored) {
                    payload = null;
                }
                var problem = problemFromXhr({ status: response.status, responseJSON: payload });
                showDataAlert(problem.messages, problem.title || 'Export failed');
                return null;
            });
        }
        var filename = module.moduleName + '.csv';
        var disposition = response.headers.get('Content-Disposition') || '';
        var match = /filename\*?=(?:UTF-8'')?"?([^";]+)"?/i.exec(disposition);
        if (match && match[1]) {
            try {
                filename = decodeURIComponent(match[1].replace(/"/g, ''));
            } catch (ignored) {
                filename = match[1].replace(/"/g, '');
            }
        }
        var countHeader = response.headers.get('X-Export-Row-Count');
        return response.blob().then(function (blob) {
            var downloadUrl = window.URL.createObjectURL(blob);
            var link = document.createElement('a');
            link.href = downloadUrl;
            link.download = filename;
            link.style.display = 'none';
            document.body.appendChild(link);
            link.click();
            document.body.removeChild(link);
            window.setTimeout(function () {
                window.URL.revokeObjectURL(downloadUrl);
            }, 1000);
            var rows = countHeader === null || countHeader === '' ? NaN : parseInt(countHeader, 10);
            showToast(isNaN(rows)
                ? 'CSV download started'
                : 'Exported ' + formatNumber(rows) + ' record' + (rows === 1 ? '' : 's') + ' to CSV');
        });
    }).catch(function () {
        if (state.auth.user) {
            showDataAlert(['Network error — the CSV could not be downloaded.'], 'Export failed');
        }
    }).then(function () {
        $('#dataExportBtn').prop('disabled', false).text('Export CSV');
    });
}

export function currentSort() {
    var parts = String((state.data && state.data.sort) || '').split(',');
    return { field: parts[0] || '', dir: (parts[1] || 'asc').toLowerCase() };
}

export function renderDataTable(module) {
    var d = state.data;
    if (!d) {
        return;
    }
    var fields = module.fields || [];
    var sort = currentSort();
    var wf = workflowEnabled(module);

    // Header
    var $headRow = el('tr');
    var $idTh = el('th');
    $idTh.append(el('button', 'sort-btn' + (sort.field === 'id' ? ' is-sorted' : ''))
        .attr('type', 'button').attr('data-sort-field', 'id')
        .append(document.createTextNode('ID '))
        .append(el('span', 'sort-indicator').text(sort.field === 'id' ? (sort.dir === 'asc' ? '▲' : '▼') : '↕')));
    $headRow.append($idTh);

    fields.forEach(function (field) {
        var $th = el('th').attr('title', (field.label || field.name) + ' · ' + field.type);
        if (field.type === 'jsonb') {
            $th.addClass('is-plain').text(field.label || field.name);
        } else {
            var active = sort.field === field.name;
            var $btn = el('button', 'sort-btn' + (active ? ' is-sorted' : ''))
                .attr('type', 'button').attr('data-sort-field', field.name);
            $btn.append(document.createTextNode((field.label || field.name) + ' '));
            $btn.append(el('span', 'sort-indicator').text(active ? (sort.dir === 'asc' ? '▲' : '▼') : '↕'));
            $th.append($btn);
        }
        $headRow.append($th);
    });
    if (wf) {
        var $statusTh = el('th');
        var statusActive = sort.field === 'workflow_status';
        var $statusBtn = el('button', 'sort-btn' + (statusActive ? ' is-sorted' : ''))
            .attr('type', 'button').attr('data-sort-field', 'workflow_status');
        $statusBtn.append(document.createTextNode('Status '));
        $statusBtn.append(el('span', 'sort-indicator').text(statusActive ? (sort.dir === 'asc' ? '▲' : '▼') : '↕'));
        $statusTh.append($statusBtn);
        $headRow.append($statusTh);
        $headRow.append(el('th', 'is-plain').text('Remarks'));
    }
    var perms = permissionFor(module.moduleName);
    var canUpdate = !!perms.canUpdate;
    var canDelete = !!perms.canDelete;
    var canRead = !!perms.canRead;
    var showActions = canUpdate || canDelete || canRead;
    if (showActions) {
        $headRow.append(el('th', 'col-actions').text('Actions'));
    }
    $('#dataHead').empty().append($headRow);

    // Body
    var $body = $('#dataBody').empty();
    d.rows.forEach(function (row) {
        var $tr = el('tr');
        $tr.append(el('td', 'col-id').text('#' + row.id));
        fields.forEach(function (field) {
            $tr.append(el('td').append(formatCell(field, row[field.name])));
        });
        if (wf) {
            $tr.append(el('td').append(workflowBadge(row.workflow_status)));
            var remarksText = row.workflow_remarks;
            var $remarksTd = el('td');
            if (remarksText === null || remarksText === undefined || String(remarksText) === '') {
                $remarksTd.append(el('span', 'cell-muted').text('—'));
            } else {
                var remarkFull = String(remarksText);
                $remarksTd.append(el('span', 'wf-remarks').text(trimText(remarkFull, 90)).attr('title', remarkFull));
            }
            $tr.append($remarksTd);
        }
        if (showActions) {
            var $actions = el('td', 'col-actions');
            var $wrap = el('div', 'row-actions');
            if (wf) {
                permittedTransitions(module, row).forEach(function (transition) {
                    $wrap.append(el('button', 'btn-row is-wf')
                        .attr('type', 'button')
                        .attr('data-row-action', 'transition')
                        .attr('data-transition-action', transition.action)
                        .attr('data-id', row.id)
                        .attr('title', transition.action + ': ' + workflowStatusLabel(transition.from) + ' → ' + workflowStatusLabel(transition.to))
                        .text(transition.label || transition.action));
                });
            }
            if (canRead) {
                $wrap.append(el('button', 'btn-row')
                    .attr('type', 'button').attr('data-row-action', 'audit').attr('data-id', row.id).text('Audit'));
            }
            if (canUpdate) {
                $wrap.append(el('button', 'btn-row')
                    .attr('type', 'button').attr('data-row-action', 'edit').attr('data-id', row.id).text('Edit'));
            }
            if (canDelete) {
                $wrap.append(el('button', 'btn-row is-danger')
                    .attr('type', 'button').attr('data-row-action', 'delete').attr('data-id', row.id).text('Delete'));
            }
            $actions.append($wrap);
            $tr.append($actions);
        }
        $body.append($tr);
    });

    var isEmpty = d.rows.length === 0;
    $('#dataTableWrap').toggleClass('d-none', isEmpty);
    $('#dataEmpty').toggleClass('d-none', !isEmpty);
    if (isEmpty) {
        if (d.q) {
            $('#dataEmptyTitle').text('No matching records');
            $('#dataEmptyText').text('Nothing matches “' + trimText(d.q, 60) + '”. Try another keyword or clear the search.');
        } else {
            $('#dataEmptyTitle').text('No records yet');
            $('#dataEmptyText').text(perms.canCreate
                ? 'Create the first record with the “New record” button.'
                : 'There are no records in this module yet, and your role cannot add them.');
        }
    }

    // Footer
    if (d.totalElements === 0) {
        $('#dataRange').text('No records');
    } else {
        var start = d.page * d.size + 1;
        var end = Math.min((d.page + 1) * d.size, d.totalElements);
        $('#dataRange').text('Showing ' + start + '–' + end + ' of ' + d.totalElements + ' record' + (d.totalElements === 1 ? '' : 's'));
    }
    $('#dataPageInfo').text(d.totalPages === 0 ? 'Page 0 of 0' : 'Page ' + (d.page + 1) + ' of ' + d.totalPages);
    $('#dataPrevBtn').prop('disabled', d.page <= 0);
    $('#dataNextBtn').prop('disabled', d.totalPages === 0 || d.page >= d.totalPages - 1);
}

/* ---------------------------------------------------------------------
 * Relation lookups (GET /api/data/{module}/lookup) and stored files
 * ------------------------------------------------------------------- */
export function lookupKey(moduleName, displayField) {
    return moduleName + '|' + (displayField || '');
}

export function ensureLookup(moduleName, displayField) {
    var key = lookupKey(moduleName, displayField);
    if (state.lookups[key]) {
        return state.lookups[key];
    }
    var entry = { status: 'loading', items: [], byId: {}, deferred: $.Deferred() };
    state.lookups[key] = entry;
    if (!can(moduleName, 'canRead')) {
        entry.status = 'failed';
        entry.deferred.reject(entry);
        return entry;
    }
    var params = {};
    if (displayField) {
        params.displayField = displayField;
    }
    apiAjax({
        url: '/api/data/' + encodeURIComponent(moduleName) + '/lookup',
        method: 'GET',
        data: params,
        cache: false
    }).done(function (list) {
        var items = Array.isArray(list) ? list : [];
        entry.items = items.map(function (item) {
            var label = item && item.label !== null && item.label !== undefined && String(item.label) !== ''
                ? String(item.label) : '#' + (item ? item.id : '');
            return { id: item ? item.id : '', label: label };
        });
        entry.byId = {};
        entry.items.forEach(function (item) {
            entry.byId[String(item.id)] = item.label;
        });
        entry.status = 'ready';
        entry.deferred.resolve(entry);
        rerenderAfterLookup(key);
    }).fail(function () {
        entry.status = 'failed';
        entry.deferred.reject(entry);
    });
    return entry;
}

export function rerenderAfterLookup(key) {
    if (!state.data) {
        return;
    }
    var module = state.modulesByName[state.data.moduleName];
    if (!module) {
        return;
    }
    var used = (module.fields || []).some(function (field) {
        return field.type === 'relation'
            && lookupKey(field.relationModule, field.relationDisplayField || '') === key;
    });
    if (used) {
        renderDataTable(module);
    }
}

export function lookupLabel(moduleName, displayField, id) {
    var entry = state.lookups[lookupKey(moduleName, displayField)];
    if (entry && entry.status === 'ready' && entry.byId[String(id)] !== undefined) {
        return entry.byId[String(id)];
    }
    return null;
}

export function storedFileName(reference) {
    var name = String(reference || '').replace(/^.*\//, '');
    var stripped = name.replace(/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}-/, '');
    return stripped || name;
}

export function fetchStoredFile(reference) {
    var deferred = $.Deferred();
    window.fetch(String(reference), {
        method: 'GET',
        headers: { 'Authorization': 'Bearer ' + getToken() }
    }).then(function (response) {
        if (response.ok) {
            return response.blob().then(function (blob) {
                deferred.resolve(blob);
            });
        }
        if (response.status === 401) {
            handleUnauthorized();
        }
        var error = new Error('HTTP ' + response.status);
        error.status = response.status;
        throw error;
    }).catch(function (error) {
        deferred.reject({ status: error && error.status ? error.status : 0 });
    });
    return deferred.promise();
}

export function downloadStoredFile(reference) {
    fetchStoredFile(reference).done(function (blob) {
        var url = window.URL.createObjectURL(blob);
        var link = document.createElement('a');
        link.href = url;
        link.download = storedFileName(reference);
        document.body.appendChild(link);
        link.click();
        document.body.removeChild(link);
        window.setTimeout(function () {
            window.URL.revokeObjectURL(url);
        }, 30000);
    }).fail(function (xhr) {
        if (xhr && xhr.status === 401) {
            return;
        }
        showToast(xhr && xhr.status === 404
            ? 'The file no longer exists on the server.'
            : 'Could not download the file.', true);
    });
}

export function buildFileLink(reference, isImage) {
    var name = storedFileName(reference);
    var $link = el('button', 'file-link' + (isImage ? ' is-image' : ''))
        .attr('type', 'button')
        .attr('data-file-ref', String(reference))
        .attr('title', 'Download ' + name);
    $link.append(el('span', 'file-link-icon').attr('aria-hidden', 'true').text(isImage ? '▣' : '▤'));
    $link.append(el('span', 'file-link-name').text(name));
    return $link;
}

export function formatBytes(bytes) {
    var size = Number(bytes) || 0;
    if (size < 1024) {
        return size + ' B';
    }
    if (size < 1024 * 1024) {
        return (size / 1024).toFixed(size < 10240 ? 1 : 0) + ' KB';
    }
    return (size / (1024 * 1024)).toFixed(1) + ' MB';
}

export function formatCell(field, value) {
    if (value === null || value === undefined) {
        return el('span', 'cell-muted').text('—');
    }
    if (field.type === 'boolean') {
        return el('span', 'value-badge ' + (value ? 'is-true' : 'is-false')).text(value ? 'Yes' : 'No');
    }
    if (field.options && field.options.length && field.type !== 'relation' && field.type !== 'jsonb'
            && field.type !== 'file' && field.type !== 'image') {
        var label = null;
        field.options.forEach(function (option) {
            var optionValue = option !== null && typeof option === 'object' && !Array.isArray(option) ? option.value : option;
            if (String(optionValue) === String(value)) {
                label = option !== null && typeof option === 'object' && !Array.isArray(option) && option.label !== undefined
                    ? String(option.label) : String(optionValue);
            }
        });
        if (label !== null) {
            return el('span', 'value-badge is-option').text(label).attr('title', String(value));
        }
    }
    if (field.type === 'relation') {
        var displayField = field.relationDisplayField || '';
        if (!state.lookups[lookupKey(field.relationModule, displayField)]) {
            ensureLookup(field.relationModule, displayField);
        }
        var relationLabel = lookupLabel(field.relationModule, displayField, value);
        if (relationLabel !== null) {
            return el('span', 'value-badge is-relation').text(relationLabel).attr('title', '#' + value);
        }
        return el('span', 'value-badge').text('#' + value);
    }
    if (field.type === 'file' || field.type === 'image') {
        var reference = String(value);
        if (reference === '') {
            return el('span', 'cell-muted').text('—');
        }
        return buildFileLink(reference, field.type === 'image');
    }
    if (field.type === 'date') {
        return el('span').text(String(value));
    }
    if (field.type === 'datetime') {
        return el('span').text(formatDateTime(value)).attr('title', String(value));
    }
    if (field.type === 'integer') {
        return el('span').text(formatNumber(value));
    }
    if (field.type === 'decimal') {
        return el('span').text(formatNumber(value));
    }
    if (field.type === 'jsonb') {
        var json;
        try {
            json = JSON.stringify(value);
        } catch (ignored) {
            json = String(value);
        }
        return el('span', 'cell-json').text(trimText(json, 80)).attr('title', json);
    }
    var text = String(value);
    if (text === '') {
        return el('span', 'cell-muted').text('—');
    }
    return el('span', 'cell-text').text(text).attr('title', text);
}

export function firstDisplayField(module) {
    if (!module || !module.fields || !module.fields.length) {
        return null;
    }
    var preferred = ['name', 'nama', 'title', 'judul', 'label', 'code', 'kod'];
    for (var i = 0; i < preferred.length; i++) {
        for (var j = 0; j < module.fields.length; j++) {
            var candidate = module.fields[j];
            if (candidate.name === preferred[i] && (candidate.type === 'string' || candidate.type === 'text')) {
                return candidate;
            }
        }
    }
    for (var k = 0; k < module.fields.length; k++) {
        if (module.fields[k].type === 'string' || module.fields[k].type === 'text') {
            return module.fields[k];
        }
    }
    return null;
}

export function findRow(id) {
    if (!state.data || !state.data.rows) {
        return null;
    }
    for (var i = 0; i < state.data.rows.length; i++) {
        if (String(state.data.rows[i].id) === String(id)) {
            return state.data.rows[i];
        }
    }
    return null;
}

export function recordSummary(module, row) {
    if (!row) {
        return '';
    }
    var field = firstDisplayField(module);
    if (field && row[field.name] !== null && row[field.name] !== undefined && String(row[field.name]) !== '') {
        return trimText(row[field.name], 48);
    }
    return '#' + row.id;
}

/* ---------------------------------------------------------------------
 * Dynamic record modal
 * ------------------------------------------------------------------- */
export function hasDefault(field) {
    return field.defaultValue !== null && field.defaultValue !== undefined;
}

export function optionValue(option) {
    return option !== null && typeof option === 'object' && !Array.isArray(option) ? option.value : option;
}

export function optionLabel(option) {
    if (option !== null && typeof option === 'object' && !Array.isArray(option)) {
        return option.label !== undefined && option.label !== null ? String(option.label) : String(option.value);
    }
    return String(option);
}

export function coerceOptionValue(field, raw) {
    if (field.type === 'integer') {
        var intValue = parseInt(raw, 10);
        return isNaN(intValue) ? raw : intValue;
    }
    if (field.type === 'boolean') {
        return raw === 'true';
    }
    return raw;
}

export function openRecordModal(mode, record) {
    var moduleName = state.data && state.data.moduleName;
    var module = state.modulesByName[moduleName];
    if (!module) {
        return;
    }
    if (mode === 'create' && !can(moduleName, 'canCreate')) {
        showToast('Your role cannot add records to this module.', true);
        return;
    }
    if (mode === 'edit' && !can(moduleName, 'canUpdate')) {
        showToast('Your role cannot edit records in this module.', true);
        return;
    }
    state.record = { moduleName: moduleName, mode: mode, id: record ? record.id : null, record: record || null };

    $('#recordFormAlert').addClass('d-none').empty();
    $('#recordModalKicker').text(mode === 'create' ? 'Create record' : 'Update record');
    $('#recordModalTitle').text(mode === 'create'
        ? 'New ' + (module.label || module.moduleName)
        : 'Edit ' + (module.label || module.moduleName) + ' · #' + record.id);
    $('#recordSaveBtn').prop('disabled', false).text(mode === 'create' ? 'Create record' : 'Save changes');

    buildRecordForm(module, mode, record);
    modalFor(document.getElementById('recordModal')).show();
}

export function buildRecordForm(module, mode, record) {
    var $wrap = $('#recordFormFields').empty();
    (module.fields || []).forEach(function (field) {
        var wide = field.type === 'text' || field.type === 'jsonb';
        var $col = el('div', 'col-12' + (wide ? '' : ' col-md-6'));
        var $group = el('div', 'record-field');

        var $label = el('label', 'form-label').attr('for', 'rf-' + field.name).text(field.label || field.name);
        if (field.required) {
            $label.append(el('span', 'req').text('*'));
        }
        $group.append($label);

        var initial = record ? record[field.name] : (mode === 'create' ? field.defaultValue : null);
        var hasOptions = field.options && field.options.length && field.type !== 'relation' && field.type !== 'jsonb'
            && field.type !== 'file' && field.type !== 'image';
        var $control = null;

        if (hasOptions) {
            $control = el('select', 'form-select').attr('id', 'rf-' + field.name).attr('data-field', field.name);
            $control.append(el('option').attr('value', '').text(field.required ? 'Select…' : '—'));
            field.options.forEach(function (option) {
                var value = optionValue(option);
                $control.append(el('option').attr('value', String(value)).text(optionLabel(option)));
            });
            if (initial !== null && initial !== undefined) {
                $control.val(String(initial));
            }
            $group.append($control);
        } else if (field.type === 'boolean') {
            var $switch = el('div', 'form-check form-switch');
            $control = el('input', 'form-check-input')
                .attr('type', 'checkbox').attr('role', 'switch')
                .attr('id', 'rf-' + field.name).attr('data-field', field.name);
            if (initial === true) {
                $control.prop('checked', true);
            }
            $switch.append($control);
            $switch.append(el('label', 'form-check-label').attr('for', 'rf-' + field.name).text('Enabled'));
            $group.append($switch);
        } else if (field.type === 'text') {
            $control = el('textarea', 'form-control').attr('id', 'rf-' + field.name).attr('data-field', field.name).attr('rows', 3);
            if (field.maxLength) {
                $control.attr('maxlength', field.maxLength);
            }
            if (initial !== null && initial !== undefined) {
                $control.val(String(initial));
            }
            $group.append($control);
        } else if (field.type === 'jsonb') {
            $control = el('textarea', 'form-control')
                .attr('id', 'rf-' + field.name).attr('data-field', field.name)
                .attr('rows', 4).attr('placeholder', '{ }').attr('spellcheck', 'false');
            if (initial !== null && initial !== undefined) {
                $control.val(JSON.stringify(initial, null, 2));
            }
            $group.append($control);
        } else if (field.type === 'relation') {
            $control = buildRelationSelect(field, initial);
            $group.append($control);
        } else if (field.type === 'file' || field.type === 'image') {
            $control = buildUploadControl(field, initial);
            $group.append($control);
        } else if (field.type === 'date') {
            $control = el('input', 'form-control').attr('type', 'date')
                .attr('id', 'rf-' + field.name).attr('data-field', field.name);
            if (initial) {
                $control.val(String(initial).slice(0, 10));
            }
            $group.append($control);
        } else if (field.type === 'datetime') {
            $control = el('input', 'form-control').attr('type', 'datetime-local')
                .attr('id', 'rf-' + field.name).attr('data-field', field.name);
            if (initial) {
                $control.val(toLocalDateTimeInput(initial));
            }
            $group.append($control);
        } else if (field.type === 'integer') {
            $control = el('input', 'form-control').attr('type', 'number').attr('step', '1')
                .attr('id', 'rf-' + field.name).attr('data-field', field.name)
                .attr('placeholder', field.required ? 'Whole number' : 'Optional');
            if (initial !== null && initial !== undefined) {
                $control.val(String(initial));
            }
            $group.append($control);
        } else if (field.type === 'decimal') {
            $control = el('input', 'form-control').attr('type', 'number').attr('step', 'any')
                .attr('id', 'rf-' + field.name).attr('data-field', field.name)
                .attr('placeholder', field.required ? 'Number' : 'Optional');
            if (initial !== null && initial !== undefined) {
                $control.val(String(initial));
            }
            $group.append($control);
        } else {
            $control = el('input', 'form-control').attr('type', 'text')
                .attr('id', 'rf-' + field.name).attr('data-field', field.name);
            if (field.maxLength) {
                $control.attr('maxlength', field.maxLength);
            }
            if (initial !== null && initial !== undefined) {
                $control.val(String(initial));
            }
            $group.append($control);
        }

        if ((field.type === 'string' || field.type === 'text') && field.maxLength) {
            $group.append(el('div', 'field-help').text('Max ' + field.maxLength + ' characters'));
        } else if (field.type === 'jsonb') {
            $group.append(el('div', 'field-help').text('Valid JSON value — object, array or scalar. Leave blank for null.'));
        } else if (field.type === 'relation') {
            $group.append(el('div', 'field-help').text('Related module: ' + field.relationModule
                + (field.relationDisplayField ? ' · label field: ' + field.relationDisplayField : '')
                + ' · up to 500 records by id'));
        } else if (field.type === 'file' || field.type === 'image') {
            $group.append(el('div', 'field-help').text((field.type === 'image'
                ? 'PNG or JPG' : 'PDF, PNG, JPG, DOCX or XLSX')
                + ' — up to 10 MB. The file uploads when you save the record.'));
        }

        $group.append(el('div', 'field-error').attr('data-error-for', field.name));
        $col.append($group);
        $wrap.append($col);
    });
}

export function buildRelationNumberInput(field, initial, targetName) {
    var $input = el('input', 'form-control').attr('type', 'number').attr('min', '1').attr('step', '1')
        .attr('id', 'rf-' + field.name).attr('data-field', field.name)
        .attr('placeholder', 'Related record ID in ' + targetName);
    if (initial !== null && initial !== undefined) {
        $input.val(String(initial));
    }
    return $input;
}

export function relationOptionText(item) {
    var label = String(item.label);
    return label === '#' + item.id ? label : label + ' (#' + item.id + ')';
}

export function fillRelationSelect($select, items, placeholder, currentValue) {
    var filter = String($select.data('relationFilter') || '').trim().toLowerCase();
    var current = currentValue === null || currentValue === undefined ? '' : String(currentValue);
    $select.empty().append(el('option').attr('value', '').text(placeholder));
    var matched = 0;
    items.forEach(function (item) {
        var id = String(item.id);
        if (filter && id !== current && relationOptionText(item).toLowerCase().indexOf(filter) === -1) {
            return;
        }
        $select.append(el('option').attr('value', id).text(relationOptionText(item)));
        matched += 1;
    });
    if (filter && matched === 0 && current === '') {
        $select.append(el('option').attr('value', '').prop('disabled', true).text('No matching records'));
    }
    if (current !== '') {
        var hasOption = false;
        $select.find('option').each(function () {
            if (this.value === current) {
                hasOption = true;
            }
        });
        if (!hasOption) {
            $select.append(el('option').attr('value', current).text('#' + current + ' (current)'));
        }
        $select.val(current);
    }
}

export function buildRelationSelect(field, initial) {
    var targetName = field.relationModule;
    if (!can(targetName, 'canRead')) {
        return buildRelationNumberInput(field, initial, targetName);
    }
    var displayField = field.relationDisplayField || '';
    var entry = ensureLookup(targetName, displayField);
    if (entry.status === 'failed') {
        return buildRelationNumberInput(field, initial, targetName);
    }
    var currentValue = initial !== null && initial !== undefined && initial !== '' ? String(initial) : '';
    var placeholder = field.required ? 'Select a record…' : '— None —';

    var $wrap = el('div', 'relation-field');
    var $search = el('input', 'form-control form-control-sm relation-search')
        .attr('type', 'search')
        .attr('placeholder', 'Search ' + targetName + '…')
        .attr('aria-label', 'Search ' + (field.label || field.name))
        .attr('autocomplete', 'off').attr('spellcheck', 'false');
    var $select = el('select', 'form-select relation-select')
        .attr('id', 'rf-' + field.name).attr('data-field', field.name);
    $select.append(el('option').attr('value', '').text('Loading options…'));
    $select.prop('disabled', true);
    $search.addClass('d-none');
    $wrap.append($search).append($select);

    entry.deferred.done(function (ready) {
        var items = ready.items || [];
        fillRelationSelect($select, items, placeholder, currentValue);
        $select.prop('disabled', false);
        if (items.length > 5) {
            $search.removeClass('d-none');
        }
        $search.on('input', function () {
            var selected = $select.val();
            $select.data('relationFilter', String($(this).val() || ''));
            fillRelationSelect($select, items, placeholder, selected);
        });
    }).fail(function () {
        var $replacement = buildRelationNumberInput(field, initial, targetName);
        if ($wrap.parent().length) {
            $wrap.replaceWith($replacement);
        }
    });
    return $wrap;
}

export function buildUploadControl(field, initial) {
    var hasInitial = initial !== null && initial !== undefined && initial !== '';
    var $wrap = el('div', 'upload-field').attr('data-upload-field', field.name);
    $wrap.append(el('input').attr('type', 'hidden').attr('id', 'rf-' + field.name)
        .attr('data-field', field.name).val(hasInitial ? String(initial) : ''));
    $wrap.append(el('input', 'form-control').attr('type', 'file')
        .attr('id', 'rf-file-' + field.name).attr('data-upload-input', field.name)
        .attr('accept', UPLOAD_ACCEPT[field.type] || ''));

    var $current = el('div', 'upload-current' + (hasInitial ? '' : ' d-none'));
    var $link = el('span', 'upload-current-link');
    if (hasInitial) {
        $link.append(buildFileLink(String(initial), field.type === 'image'));
    }
    $current.append(el('span', 'upload-current-label').text('Current:'))
        .append($link)
        .append(el('button', 'btn-row is-danger upload-remove').attr('type', 'button').text('Remove'));
    $wrap.append($current);
    $wrap.append(el('div', 'upload-pending d-none'));
    return $wrap;
}

export function clearRecordErrors() {
    $('#recordFormFields .is-invalid').removeClass('is-invalid');
    $('#recordFormFields .field-error').removeClass('is-visible').text('');
}

export function setRecordFieldError(name, message) {
    $('#recordFormFields [data-field="' + name + '"]').addClass('is-invalid');
    $('#recordFormFields [data-upload-input="' + name + '"]').addClass('is-invalid');
    var $error = $('#recordFormFields .field-error[data-error-for="' + name + '"]');
    $error.text(message).addClass('is-visible');
}

export function collectRecordPayload(module, mode, record) {
    var payload = {};
    var errors = [];

    clearRecordErrors();
    (module.fields || []).forEach(function (field) {
        var $input = $('#recordFormFields [data-field="' + field.name + '"]');
        if (!$input.length) {
            return;
        }
        if (field.type === 'boolean') {
            payload[field.name] = $input.prop('checked');
            return;
        }

        var raw = $input.val();
        raw = raw === null || raw === undefined ? '' : String(raw);
        var label = field.label || field.name;

        function addError(message) {
            errors.push({ name: field.name, message: message });
            setRecordFieldError(field.name, message);
        }

        function handleEmpty() {
            if (field.required) {
                addError(label + ' is required');
            } else {
                payload[field.name] = null;
            }
        }

        var hasOptions = field.options && field.options.length && field.type !== 'relation' && field.type !== 'jsonb'
            && field.type !== 'file' && field.type !== 'image';
        if (hasOptions) {
            if (raw === '') {
                handleEmpty();
                return;
            }
            payload[field.name] = coerceOptionValue(field, raw);
            return;
        }

        switch (field.type) {
            case 'string':
            case 'text':
                if (raw.trim() === '') {
                    handleEmpty();
                    return;
                }
                if (field.maxLength && raw.length > field.maxLength) {
                    addError(label + ' must be at most ' + field.maxLength + ' characters');
                    return;
                }
                payload[field.name] = raw;
                return;
            case 'integer':
                if (raw.trim() === '') {
                    handleEmpty();
                    return;
                }
                if (!/^-?\d+$/.test(raw.trim()) || Number(raw) < -2147483648 || Number(raw) > 2147483647) {
                    addError(label + ' must be a whole number');
                    return;
                }
                payload[field.name] = parseInt(raw, 10);
                return;
            case 'decimal':
                if (raw.trim() === '') {
                    handleEmpty();
                    return;
                }
                if (!/^-?\d+(\.\d+)?$/.test(raw.trim())) {
                    addError(label + ' must be a number such as 12.5');
                    return;
                }
                payload[field.name] = raw.trim();
                return;
            case 'date':
                if (raw.trim() === '') {
                    handleEmpty();
                    return;
                }
                if (!/^\d{4}-\d{2}-\d{2}$/.test(raw.trim())) {
                    addError(label + ' must be a valid date');
                    return;
                }
                payload[field.name] = raw.trim();
                return;
            case 'datetime': {
                if (raw.trim() === '') {
                    handleEmpty();
                    return;
                }
                var when = new Date(raw);
                if (isNaN(when.getTime())) {
                    addError(label + ' must be a valid date and time');
                    return;
                }
                payload[field.name] = when.toISOString();
                return;
            }
            case 'jsonb':
                if (raw.trim() === '') {
                    handleEmpty();
                    return;
                }
                try {
                    payload[field.name] = JSON.parse(raw);
                } catch (ignored) {
                    addError(label + ' must be valid JSON');
                }
                return;
            case 'relation':
                if (raw.trim() === '') {
                    handleEmpty();
                    return;
                }
                if (!/^\d+$/.test(raw.trim()) || Number(raw) <= 0) {
                    addError(label + ': select a related record');
                    return;
                }
                payload[field.name] = parseInt(raw, 10);
                return;
            case 'file':
            case 'image':
                if (raw.trim() === '') {
                    handleEmpty();
                    return;
                }
                payload[field.name] = raw.trim();
                return;
            default:
                payload[field.name] = raw;
        }
    });

    return { payload: payload, errors: errors };
}

export function showRecordFormErrors(errors) {
    var $alert = $('#recordFormAlert');
    $alert.removeClass('d-none').empty();
    $alert.append(el('strong').text('Please fix ' + errors.length + ' field' + (errors.length === 1 ? '' : 's') + ' before saving.'));
    var $list = el('ul');
    errors.forEach(function (error) {
        $list.append(el('li').text(error.message));
    });
    $alert.append($list);
    var first = $('#recordFormFields .is-invalid').first();
    if (first.length) {
        try {
            first[0].scrollIntoView({ block: 'center', behavior: 'smooth' });
            first.trigger('focus');
        } catch (ignored) {
            // older browsers: ignore scroll options
        }
    }
}

export function collectPendingUploads(module) {
    var uploads = [];
    var errors = [];
    (module.fields || []).forEach(function (field) {
        if (field.type !== 'file' && field.type !== 'image') {
            return;
        }
        var $input = $('#recordFormFields [data-upload-input="' + field.name + '"]');
        if (!$input.length || !$input[0].files || !$input[0].files[0]) {
            return;
        }
        var file = $input[0].files[0];
        if (file.size > UPLOAD_MAX_BYTES) {
            var message = (field.label || field.name) + ' is too large. The maximum upload size is 10 MB.';
            errors.push({ name: field.name, message: message });
            setRecordFieldError(field.name, message);
            return;
        }
        uploads.push({ field: field, file: file });
    });
    return { uploads: uploads, errors: errors };
}

export function submitRecordForm() {
    var rec = state.record;
    if (!rec) {
        return;
    }
    var module = state.modulesByName[rec.moduleName];
    if (!module) {
        return;
    }
    var result = collectRecordPayload(module, rec.mode, rec.record);
    if (result.errors.length) {
        showRecordFormErrors(result.errors);
        return;
    }
    var pending = collectPendingUploads(module);
    if (pending.errors.length) {
        showRecordFormErrors(pending.errors);
        return;
    }

    var editing = rec.mode === 'edit';
    var url = '/api/data/' + encodeURIComponent(module.moduleName) + (editing ? '/' + rec.id : '');
    var $btn = $('#recordSaveBtn');
    var idleText = editing ? 'Save changes' : 'Create record';
    $('#recordFormAlert').addClass('d-none').empty();
    $btn.prop('disabled', true).text(editing ? 'Saving…' : 'Creating…');

    function finishSave() {
        apiAjax({
            url: url,
            method: editing ? 'PUT' : 'POST',
            contentType: 'application/json',
            data: JSON.stringify(result.payload)
        }).done(function () {
            modalFor(document.getElementById('recordModal')).hide();
            showToast(editing ? 'Record updated' : 'Record created');
            loadModules(true);
            loadDataList();
        }).fail(function (xhr) {
            var problem = problemFromXhr(xhr);
            fillAlert($('#recordFormAlert'), problem.title, problem.messages);
            try {
                document.getElementById('recordModal').querySelector('.modal-body').scrollTop = 0;
            } catch (ignored) {
                // ignore
            }
        }).always(function () {
            $btn.prop('disabled', false).text(idleText);
        });
    }

    if (!pending.uploads.length) {
        finishSave();
        return;
    }

    var nextIndex = 0;
    function uploadNext() {
        if (nextIndex >= pending.uploads.length) {
            $btn.text(editing ? 'Saving…' : 'Creating…');
            finishSave();
            return;
        }
        var item = pending.uploads[nextIndex];
        nextIndex += 1;
        var formData = new FormData();
        formData.append('file', item.file);
        $btn.text('Uploading ' + nextIndex + ' of ' + pending.uploads.length + '…');
        apiAjax({
            url: '/api/files/upload',
            method: 'POST',
            data: formData,
            processData: false,
            contentType: false,
            timeout: 60000
        }).done(function (stored) {
            if (!stored || !stored.url) {
                var missing = (item.field.label || item.field.name) + ': the upload did not return a file reference.';
                setRecordFieldError(item.field.name, missing);
                showRecordFormErrors([{ name: item.field.name, message: missing }]);
                $btn.prop('disabled', false).text(idleText);
                return;
            }
            result.payload[item.field.name] = stored.url;
            $('#recordFormFields [data-field="' + item.field.name + '"]').val(stored.url);
            uploadNext();
        }).fail(function (xhr) {
            if (xhr && xhr.status === 401) {
                return;
            }
            var problem = problemFromXhr(xhr);
            var detail = problem.messages[0] || problem.title || 'upload failed';
            var message = (item.field.label || item.field.name) + ': ' + detail;
            setRecordFieldError(item.field.name, message);
            showRecordFormErrors([{ name: item.field.name, message: message }]);
            $btn.prop('disabled', false).text(idleText);
        });
    }
    uploadNext();
}

/* ---------------------------------------------------------------------
 * Delete confirmation modal
 * ------------------------------------------------------------------- */
export function openDeleteModal(module, id) {
    if (!module || !can(module.moduleName, 'canDelete')) {
        showToast('Your role cannot delete records in this module.', true);
        return;
    }
    var row = findRow(id);
    var summary = recordSummary(module, row);
    state.pendingDelete = { moduleName: module.moduleName, id: id, softDelete: !!module.softDelete };
    $('#deleteModalTitle').text('Delete ' + (module.label || module.moduleName));
    $('#deleteModalText').text('Delete ' + (module.label || module.moduleName) + ' record '
        + (summary ? '“' + summary + '”' : '#' + id) + '?');
    $('#deleteModalHint').text(module.softDelete
        ? 'Soft delete is enabled for this module: deleted_at is set to now and the record is hidden from the workspace.'
        : 'This module uses hard delete: the row is permanently removed from ' + module.tableName + '. This cannot be undone.');
    $('#deleteConfirmBtn').prop('disabled', false).text('Delete record');
    modalFor(document.getElementById('deleteModal')).show();
}

export function confirmDelete() {
    var pending = state.pendingDelete;
    if (!pending) {
        return;
    }
    var module = state.modulesByName[pending.moduleName];
    if (!module) {
        return;
    }
    var $btn = $('#deleteConfirmBtn').prop('disabled', true).text('Deleting…');
    apiAjax({
        url: '/api/data/' + encodeURIComponent(module.moduleName) + '/' + pending.id,
        method: 'DELETE'
    }).done(function () {
        modalFor(document.getElementById('deleteModal')).hide();
        showToast('Record deleted');
        state.pendingDelete = null;
        if (state.data && state.data.moduleName === module.moduleName && state.data.rows.length === 1 && state.data.page > 0) {
            state.data.page -= 1;
        }
        loadModules(true);
        loadDataList();
    }).fail(function (xhr) {
        var problem = problemFromXhr(xhr);
        modalFor(document.getElementById('deleteModal')).hide();
        showToast(problem.messages[0] || 'Could not delete the record.', true);
        if (problem.status === 404) {
            loadDataList();
        }
    }).always(function () {
        $btn.prop('disabled', false).text('Delete record');
    });
}
