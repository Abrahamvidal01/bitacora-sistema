/* Gestion de departamentos v2. Artefacto estatico: no ejecutado durante su preparacion. */
(() => {
  'use strict';
  const root = document.getElementById('departamentos-gestion');
  if (!root || root.dataset.inicializado === '2') return;
  root.dataset.inicializado = '2';
  const get = suffix => document.getElementById('departamentos-' + suffix);
  const availability = get('disponibilidad'), reload = get('recargar');
  const listStatus = get('listado-mensaje'), body = get('filas'), mutationStatus = get('operacion-mensaje');
  const form = get('formulario'), fields = get('campos'), submit = get('enviar');
  const name = get('nombre'), key = get('clave'), confirmation = get('confirmar'), createStatus = get('alta-mensaje');
  const panel = get('cambio-panel'), changeForm = get('cambio-formulario'), changeFields = get('cambio-campos');
  const changeTitle = get('cambio-titulo'), selectedName = get('seleccion-nombre'), changeHelp = get('cambio-ayuda');
  const editFields = get('edicion-textos'), editName = get('editar-nombre'), editKey = get('editar-clave');
  const changeConfirm = get('cambio-confirmar'), changeLabel = get('cambio-confirmar-etiqueta');
  const changeSubmit = get('cambio-enviar'), cancel = get('cambio-cancelar'), changeStatus = get('cambio-mensaje');
  if (![availability, reload, listStatus, body, mutationStatus, form, fields, submit, name, key, confirmation,
      createStatus, panel, changeForm, changeFields, changeTitle, selectedName, changeHelp, editFields,
      editName, editKey, changeConfirm, changeLabel, changeSubmit, cancel, changeStatus].every(Boolean)) return;
  let api, busy = false, fresh = false, uncertain = false, authBlocked = false;
  let everLoaded = false, selection = null, rowButtons = [];
  const commonUnknown = 'No se pudo confirmar el resultado de la operación. No vuelvas a enviarla. Actualiza el listado y verifica el departamento y su historial antes de decidir otra acción. Las operaciones de registro y cambio quedan bloqueadas en esta página, incluso después de consultar el listado.';
  const actions = Object.freeze({
    editar: Object.freeze({ title: 'Editar departamento', button: 'Guardar cambios', color: 'primary',
      help: 'Puedes cambiar el nombre y la clave. Se conservarán el estado y el cupo mensual.',
      confirm: 'Revisé los datos y autorizo guardar estos cambios en el departamento seleccionado.' }),
    desactivar: Object.freeze({ title: 'Desactivar departamento', button: 'Desactivar departamento', color: 'warning',
      help: 'El departamento dejará de estar disponible para nuevas operaciones que requieran un departamento activo. No se borrarán datos ni se desactivarán cuentas automáticamente. El servidor comprobará los nombramientos abiertos y las reservas no finalizadas antes de permitir la baja.',
      confirm: 'Confirmo que deseo desactivar este departamento conservando sus datos e historial.' }),
    reactivar: Object.freeze({ title: 'Reactivar departamento', button: 'Reactivar departamento', color: 'success',
      help: 'El departamento volverá a estar activo. Se conservará su cupo mensual y no se crearán cuentas ni nombramientos.',
      confirm: 'Confirmo que deseo reactivar este departamento conservando sus datos e historial.' })
  });
  function message(node, text, kind = 'info') {
    node.textContent = text; node.className = text ? 'alert alert-' + kind + ' mb-3' : '';
  }
  function javaStrip(value) {
    return value.replace(/^[\u0020\u1680\u2000-\u2006\u2008-\u200A\u2028\u2029\u205F\u3000]+|[\u0020\u1680\u2000-\u2006\u2008-\u200A\u2028\u2029\u205F\u3000]+$/gu, '');
  }
  function optionalNormalized(value) {
    if (value === null) return null;
    const text = javaStrip(value); return text === '' ? null : text;
  }
  function safeText(value, maximum, optional = false) {
    if (value === null) return optional;
    if (typeof value !== 'string' || [...value].length > maximum) return false;
    for (const char of value) {
      const code = char.codePointAt(0);
      if (code <= 31 || (code >= 127 && code <= 159) || (code >= 0xD800 && code <= 0xDFFF)) return false;
    }
    return optional || javaStrip(value) !== '';
  }
  function record(value) {
    return value !== null && typeof value === 'object' && !Array.isArray(value) &&
      Object.keys(value).sort().join(',') === 'activo,clave,cupoMensual,id,nombre' &&
      Number.isSafeInteger(value.id) && value.id > 0 && safeText(value.nombre, 100) && safeText(value.clave, 20, true) &&
      typeof value.activo === 'boolean' && (value.cupoMensual === 1 || value.cupoMensual === 4);
  }
  function catalog(value) {
    if (!Array.isArray(value) || value.length > 2000) return false;
    const ids = new Set();
    for (const row of value) { if (!record(row) || ids.has(row.id)) return false; ids.add(row.id); }
    return true;
  }
  function csrf() {
    const token = document.querySelector('meta[name="_csrf"]')?.content;
    const header = document.querySelector('meta[name="_csrf_header"]')?.content;
    if (!token || /[\r\n]/.test(token) || !header || !/^X-[A-Z0-9-]+$/i.test(header)) return null;
    return { token, header };
  }
  function controls() {
    const blocked = busy || !fresh || uncertain || authBlocked || !csrf();
    fields.disabled = Boolean(blocked); submit.disabled = Boolean(blocked);
    changeFields.disabled = Boolean(blocked || !selection); changeSubmit.disabled = Boolean(blocked || !selection);
    for (const button of rowButtons) button.disabled = Boolean(blocked);
    cancel.disabled = busy || !selection; reload.disabled = busy || authBlocked;
    root.setAttribute('aria-busy', String(busy));
  }
  function resetSelection() {
    selection = null; changeForm.reset(); panel.hidden = true; selectedName.textContent = ''; message(changeStatus, '');
  }
  function clearList() { fresh = false; body.replaceChildren(); rowButtons = []; resetSelection(); }
  function denied() {
    authBlocked = true; clearList(); form.reset(); message(createStatus, ''); message(mutationStatus, '');
    root.hidden = true; root.style.display = 'none';
    message(availability, 'La sesión o los permisos no permiten gestionar departamentos. Recarga la página e inicia sesión de nuevo si corresponde.', 'warning');
  }
  function selectAction(row, action) {
    if (busy || !fresh || uncertain || authBlocked || !csrf() || !actions[action]) return;
    if ((action === 'desactivar' && !row.activo) || (action === 'reactivar' && row.activo)) return;
    resetSelection();
    const snapshot = Object.freeze({ id: row.id, nombre: row.nombre, clave: row.clave, activo: row.activo, cupoMensual: row.cupoMensual });
    selection = Object.freeze({ row: snapshot, action });
    const definition = actions[action];
    changeTitle.textContent = definition.title; selectedName.textContent = snapshot.nombre;
    changeHelp.textContent = definition.help; changeLabel.textContent = definition.confirm;
    changeSubmit.textContent = definition.button; changeSubmit.className = 'btn btn-' + definition.color;
    editFields.hidden = action !== 'editar'; editName.required = action === 'editar';
    editName.value = snapshot.nombre; editKey.value = snapshot.clave === null ? '' : snapshot.clave;
    panel.hidden = false; controls(); changeTitle.focus();
  }
  function showRows(rows) {
    const fragment = document.createDocumentFragment();
    for (const value of rows) {
      const row = Object.freeze({ ...value }), tr = document.createElement('tr');
      for (const text of [row.nombre, row.clave === null || row.clave === '' ? '—' : row.clave]) {
        const td = document.createElement('td'); td.className = 'text-break'; td.textContent = text; tr.append(td);
      }
      const state = document.createElement('td'), badge = document.createElement('span');
      badge.className = 'badge ' + (row.activo ? 'bg-success' : 'bg-secondary');
      badge.textContent = row.activo ? 'Activo' : 'Inactivo'; state.append(badge); tr.append(state);
      const quota = document.createElement('td'); quota.textContent = String(row.cupoMensual); tr.append(quota);
      const buttons = document.createElement('td'), group = document.createElement('div'); group.className = 'd-flex flex-wrap gap-2';
      for (const action of ['editar', row.activo ? 'desactivar' : 'reactivar']) {
        const button = document.createElement('button'); button.type = 'button';
        button.className = 'btn btn-sm btn-outline-' + actions[action].color;
        button.textContent = action === 'editar' ? 'Editar' : row.activo ? 'Desactivar' : 'Reactivar';
        button.setAttribute('aria-label', button.textContent + ': ' + row.nombre); button.disabled = true;
        button.addEventListener('click', () => selectAction(row, action)); rowButtons.push(button); group.append(button);
      }
      buttons.append(group); tr.append(buttons); fragment.append(tr);
    }
    body.replaceChildren(fragment);
  }
  async function request(url, options, consume) {
    const controller = new AbortController(), timer = window.setTimeout(() => controller.abort(), 30000);
    try {
      const response = await fetch(url, { credentials: 'same-origin', redirect: 'error', cache: 'no-store', ...options, signal: controller.signal });
      return await consume(response);
    } finally { window.clearTimeout(timer); }
  }
  async function json(response) {
    if (!/^application\/json(?:;|$)/i.test(response.headers.get('content-type') || '')) throw new Error('Formato no valido');
    return await response.json();
  }
  function markUnknown() {
    uncertain = true; clearList(); message(createStatus, '');
    message(listStatus, 'Consulta de nuevo para comprobar el resultado.'); message(mutationStatus, commonUnknown, 'warning');
  }
  async function load() {
    if (busy || authBlocked) return;
    busy = true; clearList(); controls(); message(listStatus, 'Consultando departamentos…');
    try {
      await request(api.href, { method: 'GET', headers: { Accept: 'application/json' } }, async response => {
        if (response.status === 401 || response.status === 403) { denied(); return; }
        if (response.status !== 200) throw new Error('Consulta rechazada');
        const rows = await json(response); if (!catalog(rows)) throw new Error('Listado no valido');
        showRows(rows); fresh = true; everLoaded = true; root.hidden = false; root.style.removeProperty('display');
        message(availability, '');
        message(listStatus, rows.length ? 'Listado actualizado. Incluye departamentos activos e inactivos.' : 'Todavía no hay departamentos registrados.');
        if (!csrf() && !uncertain) message(mutationStatus, 'Las operaciones de registro y cambio no están disponibles. Recarga la página para recuperar la protección de la sesión.', 'warning');
      });
    } catch (_) {
      clearList(); message(everLoaded ? listStatus : availability, 'No se pudo consultar el listado. Es necesaria una consulta válida antes de registrar o modificar departamentos.', 'warning');
    } finally { busy = false; controls(); }
  }
  function snapshotPayload(row) {
    const payload = new URLSearchParams(); payload.set('nombreEsperado', row.nombre);
    payload.set('claveEsperadaNula', String(row.clave === null));
    if (row.clave !== null) payload.set('claveEsperada', row.clave);
    payload.set('activoEsperado', String(row.activo)); payload.set('cupoEsperado', String(row.cupoMensual)); return payload;
  }
  async function mutate(url, payload, statusNode, expectedStatus, validResult, successText) {
    if (busy || !fresh || uncertain || authBlocked) return;
    const security = csrf(); if (!security) { controls(); return; }
    busy = true; controls(); message(statusNode, 'Procesando operación…');
    try {
      await request(url, { method: 'POST', headers: { Accept: 'application/json',
        'Content-Type': 'application/x-www-form-urlencoded;charset=UTF-8', [security.header]: security.token },
        body: payload.toString() }, async response => {
        if (response.status === 401 || response.status === 403) { denied(); return; }
        if (response.status === 400) {
          const error = await json(response);
          if (error !== null && typeof error === 'object' && !Array.isArray(error) && Object.keys(error).length === 1 && error.error === 'Solicitud invalida.') {
            message(statusNode, 'El servidor rechazó los datos. Revísalos antes de enviar de nuevo.', 'warning'); return;
          }
          throw new Error('Rechazo no reconocido');
        }
        if (response.status !== expectedStatus) throw new Error('Resultado no confirmado');
        const result = await json(response); if (!record(result) || !validResult(result)) throw new Error('Respuesta no valida');
        form.reset(); clearList(); message(createStatus, '');
        message(listStatus, 'Actualiza el listado antes de realizar otra operación.'); message(mutationStatus, successText, 'success');
      });
    } catch (_) { markUnknown(); }
    finally { busy = false; controls(); }
  }
  form.addEventListener('submit', async event => {
    event.preventDefault(); if (busy || !fresh || uncertain || authBlocked || !csrf()) return;
    const rawName = name.value, rawKey = key.value;
    if (!safeText(rawName, 100) || !safeText(rawKey, 20, true)) {
      message(createStatus, 'Indica un nombre de hasta 100 caracteres y, si deseas, una clave de hasta 20. No uses caracteres de control.', 'warning'); return;
    }
    if (!confirmation.checked || !form.reportValidity()) return;
    const payload = new URLSearchParams(); payload.set('nombre', rawName); payload.set('clave', rawKey);
    await mutate(api.href, payload, createStatus, 201,
      row => row.activo === true && row.cupoMensual === 1 && row.nombre === javaStrip(rawName) && row.clave === optionalNormalized(rawKey),
      'Departamento registrado. No se creó ninguna cuenta ni nombramiento. Actualiza el listado para continuar.');
  });
  changeForm.addEventListener('submit', async event => {
    event.preventDefault(); if (busy || !fresh || uncertain || authBlocked || !csrf() || !selection) return;
    const chosen = selection; if (!changeConfirm.checked || !changeForm.reportValidity()) return;
    const payload = snapshotPayload(chosen.row), rawName = editName.value, rawKey = editKey.value;
    if (chosen.action === 'editar') {
      if (!safeText(rawName, 100) || !safeText(rawKey, 20, true)) {
        message(changeStatus, 'Revisa el nombre obligatorio (hasta 100 caracteres) y la clave opcional (hasta 20). No uses caracteres de control.', 'warning'); return;
      }
      if (javaStrip(rawName) === chosen.row.nombre && optionalNormalized(rawKey) === chosen.row.clave) { message(changeStatus, 'No hay cambios que guardar.', 'info'); return; }
      payload.set('nombre', rawName); payload.set('clave', rawKey);
    }
    const url = api.href + '/' + String(chosen.row.id) + '/' + chosen.action;
    const resultValid = row => row.id === chosen.row.id && row.cupoMensual === chosen.row.cupoMensual &&
      (chosen.action === 'editar' ? row.activo === chosen.row.activo && row.nombre === javaStrip(rawName) && row.clave === optionalNormalized(rawKey)
        : row.nombre === chosen.row.nombre && row.clave === chosen.row.clave && row.activo === (chosen.action === 'reactivar'));
    const success = chosen.action === 'editar' ? 'Cambios guardados. Se conservaron el estado y el cupo mensual.'
      : chosen.action === 'desactivar' ? 'Departamento desactivado. Se conservaron sus datos y su cupo mensual; no se desactivaron cuentas automáticamente.'
      : 'Departamento reactivado. Se conservaron sus datos y su cupo mensual; no se crearon cuentas ni nombramientos.';
    await mutate(url, payload, changeStatus, 200, resultValid, success + ' Actualiza el listado para continuar.');
  });
  cancel.addEventListener('click', () => { if (busy) return; resetSelection(); controls(); });
  reload.addEventListener('click', () => { void load(); });
  try {
    const raw = root.getAttribute('data-api'); if (!raw || raw.includes('?') || raw.includes('#')) throw new Error('Ruta no valida');
    api = new URL(raw, window.location.href);
    if (api.origin !== window.location.origin || !/^https?:$/.test(api.protocol) || api.username || api.password ||
        !api.pathname.endsWith('/supervisor/api/departamentos') || api.search || api.hash) throw new Error('Ruta no valida');
  } catch (_) { message(availability, 'La gestión de departamentos no está disponible.', 'warning'); return; }
  controls(); void load();
})();
