/* NoCode Workspace UI - compatibility entry point.
 *
 * The workspace UI is split into native ES modules in this directory (core.js, api.js,
 * auth.js, datatable.js, workflow.js, studio.js, admin.js and main.js). index.html loads
 * /js/main.js directly with <script type="module">. This file stays as a thin module so
 * /js/app.js and the /app.js alias keep working for older bookmarks or embeds.
 */
import './main.js';
