/* Pantalla de departamentos v1. Artefacto estatico; no ejecutado durante su preparacion. */
(() => {
  'use strict';
  const root = document.getElementById('departamentos-gestion');
  if (!root || root.dataset.inicializado === '1') return;
  root.dataset.inicializado = '1';
  const get = id => document.getElementById('departamentos-' + id);
  const form = get('formulario'), fields = get('campos'), submit = get('enviar');
  const reload = get('recargar'), body = get('filas'), listStatus = get('listado-mensaje');
  const createStatus = get('alta-mensaje'), availability = get('disponibilidad');
  const name = get('nombre'), key = get('clave'), confirmation = get('confirmar');
  if (![form, fields, submit, reload, body, listStatus, createStatus,
        availability, name, key, confirmation].every(Boolean)) return;
  let busy = false, fresh = false, uncertain = false, authBlocked = false;
  let everLoaded = false, api;
  const unknown = 'No se pudo confirmar el resultado. No vuelvas a enviarlo. Actualiza el listado y verifica si el departamento quedó registrado antes de intentar otra alta.';
  const locked = ' El alta permanece bloqueada en esta página, incluso después de consultar el listado.';
  const message = (node, text, kind = 'info') => {
    node.textContent = text;
    node.className = text ? 'alert alert-' + kind + ' mb-3' : '';
  };
  function csrf() {
    const token = document.querySelector('meta[name="_csrf"]')?.content;
    const header = document.querySelector('meta[name="_csrf_header"]')?.content;
    if (!token || /[\r\n]/.test(token) || !header || !/^X-[A-Z0-9-]+$/i.test(header)) return null;
    return { token, header };
  }
  function controls() {
    const blocked = busy || !fresh || uncertain || authBlocked || !csrf();
    fields.disabled = Boolean(blocked);
    submit.disabled = Boolean(blocked);
    reload.disabled = busy || authBlocked;
    root.setAttribute('aria-busy', String(busy));
  }
  function safeText(value, max, optional = false) {
    if (value === null) return optional;
    if (typeof value !== 'string' || [...value].length > max) return false;
    for (const char of value) {
      const code = char.codePointAt(0);
      if (code <= 31 || (code >= 127 && code <= 159) ||
          (code >= 0xD800 && code <= 0xDFFF)) return false;
    }
    return optional || value.trim().length > 0;
  }
  function record(value) {
    if (!value || typeof value !== 'object' || Array.isArray(value)) return false;
    const keys = Object.keys(value).sort().join(',');
    return keys === 'activo,clave,cupoMensual,id,nombre' &&
      Number.isSafeInteger(value.id) && value.id > 0 &&
      safeText(value.nombre, 100) && safeText(value.clave, 20, true) &&
      typeof value.activo === 'boolean' && [1, 4].includes(value.cupoMensual);
  }
  function catalog(value) {
    if (!Array.isArray(value) || value.length > 2000) return false;
    const ids = new Set();
    for (const row of value) {
      if (!record(row) || ids.has(row.id)) return false;
      ids.add(row.id);
    }
    return true;
  }
  function clearList() {
    fresh = false;
    body.replaceChildren();
  }
  function denied() {
    authBlocked = true;
    clearList();
    form.reset();
    message(availability, '');
    message(createStatus, '');
    if (everLoaded) {
      message(listStatus, 'La sesión o los permisos ya no permiten esta operación. Recarga la página e inicia sesión de nuevo.', 'warning');
    }
  }
  function showRows(rows) {
    const fragment = document.createDocumentFragment();
    for (const row of rows) {
      const tr = document.createElement('tr');
      for (const text of [row.nombre, row.clave === null || row.clave === '' ? '—' : row.clave]) {
        const td = document.createElement('td');
        td.className = 'text-break';
        td.textContent = text;
        tr.append(td);
      }
      const state = document.createElement('td');
      const badge = document.createElement('span');
      badge.className = 'badge ' + (row.activo ? 'bg-success' : 'bg-secondary');
      badge.textContent = row.activo ? 'Activo' : 'Inactivo';
      state.append(badge);
      tr.append(state);
      const quota = document.createElement('td');
      quota.textContent = String(row.cupoMensual);
      tr.append(quota);
      fragment.append(tr);
    }
    body.replaceChildren(fragment);
  }
  async function request(options, consume) {
    const controller = new AbortController();
    const timer = window.setTimeout(() => controller.abort(), 30000);
    try {
      const response = await fetch(api.href, {
        credentials: 'same-origin', redirect: 'error', cache: 'no-store',
        ...options, signal: controller.signal
      });
      return await consume(response);
    } finally {
      window.clearTimeout(timer);
    }
  }
  async function json(response) {
    const type = response.headers.get('content-type') || '';
    if (!/^application\/json(?:;|$)/i.test(type)) throw new Error('Formato no valido');
    return await response.json();
  }
  async function load() {
    if (busy || authBlocked) return;
    busy = true;
    clearList();
    controls();
    message(listStatus, 'Consultando departamentos…');
    try {
      await request({ method: 'GET', headers: { Accept: 'application/json' } }, async response => {
        if (response.status === 401 || response.status === 403) { denied(); return; }
        if (response.status !== 200) throw new Error('Consulta rechazada');
        const rows = await json(response);
        if (!catalog(rows)) throw new Error('Listado no valido');
        showRows(rows);
        fresh = true;
        everLoaded = true;
        root.hidden = false;
        root.style.removeProperty('display');
        message(availability, '');
        message(listStatus, rows.length ? 'Listado actualizado. Incluye departamentos activos e inactivos.' : 'Todavía no hay departamentos registrados.');
        if (!csrf() && !uncertain) {
          message(createStatus, 'El alta no está disponible. Recarga la página para recuperar la protección de la sesión.', 'warning');
        }
      });
    } catch (_) {
      clearList();
      message(everLoaded ? listStatus : availability, 'No se pudo consultar el listado. No se permite registrar departamentos sin una consulta válida.', 'warning');
    } finally {
      busy = false;
      controls();
    }
  }
  function markUnknown(prefix = '') {
    uncertain = true;
    clearList();
    message(listStatus, 'Consulta de nuevo para comprobar el resultado.');
    message(createStatus, prefix + unknown + locked, 'warning');
  }
  form.addEventListener('submit', async event => {
    event.preventDefault();
    if (busy || !fresh || uncertain || authBlocked) return;
    const security = csrf();
    if (!security) { controls(); return; }
    if (!safeText(name.value, 1000) || !safeText(key.value, 1000, true)) {
      message(createStatus, 'Usa texto sin caracteres de control en el nombre y la clave.', 'warning');
      return;
    }
    name.value = name.value.trim();
    key.value = key.value.trim();
    if (!safeText(name.value, 100) || !safeText(key.value, 20, true)) {
      message(createStatus, 'Revisa el nombre obligatorio (hasta 100 caracteres) y la clave opcional (hasta 20).', 'warning');
      return;
    }
    if (!confirmation.checked || !form.reportValidity()) return;
    busy = true;
    controls();
    message(createStatus, 'Registrando departamento…');
    const payload = new URLSearchParams();
    payload.set('nombre', name.value);
    payload.set('clave', key.value);
    try {
      await request({
        method: 'POST',
        headers: { Accept: 'application/json',
          'Content-Type': 'application/x-www-form-urlencoded;charset=UTF-8',
          [security.header]: security.token },
        body: payload.toString()
      }, async response => {
        if (response.status === 401 || response.status === 403) { denied(); return; }
        if (response.status === 409) { markUnknown('Hubo un conflicto al registrar. '); return; }
        if (response.status === 400) {
          const error = await json(response);
          if (error && Object.keys(error).length === 1 && error.error === 'Solicitud invalida.') {
            message(createStatus, 'El servidor rechazó los datos. Revisa el nombre y la clave antes de volver a enviar.', 'warning');
            return;
          }
          throw new Error('Rechazo no reconocido');
        }
        if (response.status !== 201) throw new Error('Resultado no confirmado');
        const created = await json(response);
        if (!record(created) || created.activo !== true || created.cupoMensual !== 1) {
          throw new Error('Respuesta de alta no valida');
        }
        form.reset();
        clearList();
        message(listStatus, 'Actualiza el listado antes de registrar otro departamento.');
        message(createStatus, 'Departamento registrado. No se creó ninguna cuenta ni nombramiento. Para seleccionarlo al registrar una cuenta, usa «Volver a consultar departamentos» en ese formulario.', 'success');
      });
    } catch (_) {
      markUnknown();
    } finally {
      busy = false;
      controls();
    }
  });
  reload.addEventListener('click', () => { void load(); });
  try {
    const raw = root.getAttribute('data-api');
    if (!raw || raw.includes('?') || raw.includes('#')) throw new Error('Ruta no valida');
    api = new URL(raw, window.location.href);
    if (api.origin !== window.location.origin || api.username || api.password ||
        !api.pathname.endsWith('/supervisor/api/departamentos') || api.search || api.hash) {
      throw new Error('Ruta no valida');
    }
  } catch (_) {
    message(availability, 'La consulta de departamentos no está disponible.', 'warning');
    return;
  }
  controls();
  void load();
})();
