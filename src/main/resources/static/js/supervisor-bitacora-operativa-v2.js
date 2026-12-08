(() => {
  'use strict';

  const root = document.getElementById('bitacora-operativa-supervisor');
  if (!root) return;

  const ZONE = 'America/Mexico_City';
  const MONTH = /^[1-9][0-9]{3}-(?:0[1-9]|1[0-2])$/;
  const LOCAL_TIME = /^[1-9][0-9]{3}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}(?::[0-9]{2})?$/;
  const LOCAL_MINUTE = /^[1-9][0-9]{3}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}$/;
  const BLANK = /^[\u0009-\u000d\u001c-\u0020\u1680\u2000-\u2006\u2008-\u200a\u2028\u2029\u205f\u3000]*$/u;
  const FORBIDDEN = /[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f-\u009f\u2028\u2029\ud800-\udfff]/u;
  const DELIVERY = { key: 'ENTREGA', path: 'entrega', label: 'entrega', state: 'ENTREGADA' };
  const RETURN = { key: 'DEVOLUCION', path: 'devolucion', label: 'devolución', state: 'RECIBIDA' };
  const OPTIONS = { credentials: 'same-origin', cache: 'no-store', redirect: 'error' };
  const ACCEPT = { Accept: 'application/json' };
  const UNKNOWN = { kind: 'unknown', message: 'No se pudo confirmar el registro. Revisa el estado de la bitácora; el envío no se repetirá automáticamente.' };
  const QUERY_FAILED = 'No se obtuvo una consulta verificable. Revisa tu sesión y conexión.';

  function element(tag, value, css) {
    const el = document.createElement(tag);
    if (value !== undefined) el.textContent = value;
    if (css) el.className = css;
    return el;
  }

  function sameOriginUrl(raw) {
    if (!raw) return null;
    try {
      const url = new URL(raw, location.href);
      return url.origin === location.origin && !url.username && !url.password && !url.hash ? url : null;
    } catch (_) { return null; }
  }

  function live(value, css) {
    const el = element('p', value, css);
    el.setAttribute('role', 'status');
    el.setAttribute('aria-live', 'polite');
    return el;
  }

  function display(value, fallback = '') {
    return typeof value === 'string' && value ? value : fallback;
  }

  function note(label, value, fallback) {
    const el = element('p', `${label}: ${display(value, fallback)}`, 'mt-2');
    el.style.whiteSpace = 'pre-wrap';
    return el;
  }

  const readBase = sameOriginUrl(root.dataset.api);
  const writeBase = sameOriginUrl(root.dataset.writeApi);
  root.append(element('h2', 'Bitácora de entrega y recepción', 'h4'));
  root.append(element('p', 'Consulta reservas aprobadas vinculadas a tu cuenta. Solo puedes registrar las operaciones habilitadas en la consulta del mes.', 'text-muted'));

  const query = element('form', undefined, 'd-flex gap-2 align-items-end flex-wrap mb-3');
  const monthLabel = element('label', 'Mes del evento', 'form-label mb-0');
  const monthInput = element('input', undefined, 'form-control');
  monthInput.type = 'month';
  monthInput.required = true;
  monthInput.min = '1000-01';
  monthInput.max = '9998-12';
  const parts = new Intl.DateTimeFormat('en', { timeZone: ZONE, year: 'numeric', month: '2-digit' }).formatToParts(new Date());
  monthInput.value = `${parts.find(part => part.type === 'year').value}-${parts.find(part => part.type === 'month').value}`;
  const consult = element('button', 'Consultar bitácora', 'btn btn-primary');
  consult.type = 'submit';
  monthLabel.append(monthInput);
  query.append(monthLabel, consult);
  const status = live('Selecciona el mes y consulta.');
  const writeStatus = live('', 'mb-2');
  const results = element('div');
  root.append(query, status, writeStatus, results);

  let generation = 0;
  let selectedMonth = monthInput.value;
  let activeQuery = null;
  let snapshot = null;
  let writing = false;
  // Un resultado incierto puede seguir procesándose en el servidor aun después de un GET.
  // Solo guardamos en memoria los reenvíos bloqueados; otras acciones nuevas aún dependen del GET.
  const blocked = new Set();

  async function json(response) {
    const media = (response.headers.get('Content-Type') || '').split(';')[0].trim().toLowerCase();
    if (media !== 'application/json') throw new Error('Respuesta no JSON');
    return await response.json();
  }

  async function readMonth(month, controller) {
    if (!readBase) return { error: QUERY_FAILED };
    const timer = setTimeout(() => controller.abort(), 30000);
    try {
      const url = new URL(readBase.href);
      url.searchParams.set('mes', month);
      const response = await fetch(url, { ...OPTIONS, headers: ACCEPT, signal: controller.signal });
      if (!response.ok) {
        if (response.status === 401 || response.status === 403) return { error: 'Acceso no autorizado o sesión vencida. Inicia sesión nuevamente.' };
        if (response.status === 409) return { error: 'El mes supera el límite de consulta. No se muestran resultados parciales.' };
        return { error: QUERY_FAILED };
      }
      const data = await json(response);
      if (!data || data.mes !== month || !Array.isArray(data.reservas) || data.reservas.length > 200
          || data.reservas.some(row => !row || typeof row !== 'object' || Array.isArray(row))) {
        return { error: QUERY_FAILED };
      }
      return { rows: data.reservas };
    } catch (_) {
      return { error: QUERY_FAILED };
    } finally {
      clearTimeout(timer);
    }
  }

  function invalidate() {
    generation += 1;
    if (activeQuery) activeQuery.abort();
    activeQuery = null;
    snapshot = null;
    results.replaceChildren();
  }

  function monthChanged() {
    if (monthInput.value === selectedMonth) return;
    selectedMonth = monthInput.value;
    invalidate();
    consult.disabled = writing;
    if (!writing) writeStatus.textContent = '';
    status.textContent = writing ? 'Espera a que termine la operación antes de consultar el mes seleccionado.' : 'Consulta el mes seleccionado para ver sus reservas.';
  }

  monthInput.addEventListener('input', monthChanged);
  monthInput.addEventListener('change', monthChanged);

  query.addEventListener('submit', async event => {
    event.preventDefault();
    monthChanged();
    if (writing || !query.reportValidity()) return;
    const month = monthInput.value;
    if (!MONTH.test(month) || month < monthInput.min || month > monthInput.max) {
      status.textContent = 'Selecciona un mes válido.';
      return;
    }
    invalidate();
    const version = generation;
    const controller = new AbortController();
    activeQuery = controller;
    consult.disabled = true;
    writeStatus.textContent = '';
    status.textContent = 'Consultando…';
    const result = await readMonth(month, controller);
    if (generation !== version || monthInput.value !== month) return;
    activeQuery = null;
    consult.disabled = false;
    showRead(result, month, version);
  });

  function validId(id) {
    return Number.isSafeInteger(id) && id > 0;
  }

  function getAction(row) {
    if (row.accionDisponible === DELIVERY.key) return DELIVERY;
    if (row.accionDisponible === RETURN.key) return RETURN;
    return null;
  }

  function showRead(result, month, version) {
    results.replaceChildren();
    snapshot = null;
    if (result.error) {
      status.textContent = result.error;
      return;
    }
    const rows = result.rows;
    status.textContent = `${rows.length} reserva(s) aprobada(s) en ${month}.`;
    if (!rows.length) {
      results.append(element('p', 'No hay reservas aprobadas para este mes.', 'text-muted'));
      return;
    }
    const current = { month, version };
    snapshot = current;
    const ids = new Set();
    const duplicateIds = new Set();
    for (const { id } of rows) {
      if (!validId(id)) continue;
      if (ids.has(id)) duplicateIds.add(id);
      ids.add(id);
    }
    const wrap = element('div', undefined, 'table-responsive');
    const table = element('table', undefined, 'table table-striped align-middle');
    table.append(element('caption', 'Los horarios programados del evento no son horas reales de entrega o devolución.'));
    const head = element('thead');
    const columns = element('tr');
    for (const title of ['Folio y evento', 'Fecha y horario programados', 'Espacio y departamento', 'Bitácora', 'Detalle']) {
      const th = element('th', title);
      th.scope = 'col';
      columns.append(th);
    }
    head.append(columns);
    table.append(head);
    const body = element('tbody');
    for (const row of rows) {
      const tr = element('tr');
      const event = element('td');
      event.append(element('strong', display(row.folio, '—')), element('div', display(row.evento)));
      const schedule = element('td');
      schedule.append(element('div', display(row.fecha)), element('div', `${display(row.inicio, '—')}–${display(row.fin, '—')}`));
      const place = element('td');
      place.append(element('div', display(row.espacio)), element('div', display(row.departamento), 'small text-muted'));
      const last = element('td');
      const detail = element('details');
      const action = getAction(row);
      const id = row.id;
      detail.append(element('summary', 'Ver datos'));
      detail.append(note('Recursos externos declarados', row.recursosExternos, 'Sin descripción registrada'));
      detail.append(note('Entrada real registrada', row.entradaReal, 'Sin registrar'));
      detail.append(note('Salida real registrada', row.salidaReal, 'Sin registrar'));
      if (action === RETURN) {
        detail.append(note('Observaciones de la entrega', row.observacionesEntrega, 'Sin observaciones registradas'));
      }
      if (row.estadoBitacora === 'RECIBIDA') {
        if (typeof row.observacionesEntregaCerrada === 'string' && row.observacionesEntregaCerrada.trim()) {
          detail.append(note('Observaciones de la entrega', row.observacionesEntregaCerrada));
        }
        if (typeof row.observacionesRecepcion === 'string' && row.observacionesRecepcion.trim()) {
          detail.append(note('Observaciones de la devolución', row.observacionesRecepcion));
        }
          const tieneNotasDeCierre = [row.observacionesEntregaCerrada, row.observacionesRecepcion]
              .some(value => typeof value === 'string' && value.trim() !== '');

          if (tieneNotasDeCierre && validId(id) && !duplicateIds.has(id) && readBase) {
              const url = new URL(readBase.href);
              url.pathname = `${url.pathname.replace(/\/+$/, '')}/${id}/evidencia.pdf`;
              url.search = '';
              url.hash = '';

              const enlace = element('a', 'Descargar evidencia', 'btn btn-outline-primary btn-sm');
              enlace.href = url.href;
              detail.append(enlace);
          }
      }
      if (action && validId(id) && !duplicateIds.has(id) && writeBase && !writeBase.search) {
        const key = `${id}:${action.key}`;
        if (blocked.has(key)) {
          detail.append(element('p', 'No se puede volver a enviar esta operación desde esta página. Verifica el estado mostrado.', 'text-muted'));
        } else {
          detail.append(actionForm(current, id, action, key));
          detail.firstChild.textContent = `Ver datos y registrar ${action.label}`;
        }
      }
      last.append(detail);
      tr.append(event, schedule, place, element('td', display(row.estadoBitacora, '—')), last);
      body.append(tr);
    }
    table.append(body);
    wrap.append(table);
    results.append(wrap);
  }

  function field(tag, name, title, required) {
    const label = element('label', title, 'form-label d-block mb-2');
    const input = element(tag, undefined, 'form-control');
    input.name = name;
    input.required = required;
    if (tag === 'textarea') input.rows = 3;
    label.append(input);
    return { label, input };
  }

  function actionForm(current, id, action, key) {
    const form = element('form', undefined, 'border-top mt-3 pt-3');
    const time = field('input', 'horaReal', `Hora real de ${action.label} (hora de Ciudad de México)`, true);
    time.input.type = 'datetime-local';
    time.input.min = '1000-01-01T00:00';
    time.input.max = '9999-12-31T23:59';
    time.input.step = '60';
    const conditions = field('textarea', 'condicionesEspacio', 'Condiciones del espacio (obligatorio)', true);
    const school = field('textarea', 'materialesEscuela', 'Inventario de la escuela (opcional)', false);
    const requisition = field('textarea', 'materialesRequisicion', 'Materiales de requisición (opcional)', false);
    const annotations = [conditions.input, school.input, requisition.input];
    const help = element('p', 'Máximo 1,000 caracteres por observación. No reportes consumibles faltantes en este formulario. Los recursos externos declarados son informativos; no se copian a los materiales.', 'small text-muted');
    const submit = element('button', `Registrar ${action.label}`, 'btn btn-primary');
    submit.type = 'submit';
    const feedback = live('', 'small');
    form.append(time.label, conditions.label, school.label, requisition.label, help, submit, feedback);

    function validate() {
      time.input.setCustomValidity(LOCAL_MINUTE.test(time.input.value) ? '' : 'Indica una fecha y hora local válidas.');
      for (const input of annotations) {
        const text = input.value;
        let error = '';
        if (input.required && BLANK.test(text)) error = 'Describe las condiciones del espacio.';
        else if (text.length > 2000 || Array.from(text).length > 1000) error = 'Usa como máximo 1,000 caracteres.';
        else if (FORBIDDEN.test(text)) error = 'Quita los caracteres de control no permitidos.';
        input.setCustomValidity(error);
      }
      return form.reportValidity();
    }
    for (const input of [time.input, ...annotations]) {
      input.addEventListener('input', () => input.setCustomValidity(''));
    }

    form.addEventListener('submit', async event => {
      event.preventDefault();
      if (writing || blocked.has(key) || snapshot !== current || generation !== current.version
          || monthInput.value !== current.month || !validate()) return;
      let headers;
      try {
        const headerName = document.querySelector('meta[name="_csrf_header"]')?.content.trim();
        const token = document.querySelector('meta[name="_csrf"]')?.content.trim();
        if (!headerName || !token) throw new Error('Falta CSRF');
        headers = new Headers({ ...ACCEPT, 'Content-Type': 'application/x-www-form-urlencoded;charset=UTF-8' });
        if (headers.has(headerName)) throw new Error('Encabezado CSRF no válido');
        headers.set(headerName, token);
      } catch (_) {
        feedback.textContent = 'No se envió la operación: no se pudo verificar la protección de la sesión. Recarga el panel o inicia sesión nuevamente.';
        return;
      }
      const url = new URL(writeBase.href);
      url.pathname = `${url.pathname.replace(/\/+$/, '')}/${id}/${action.path}`;
      const body = new URLSearchParams({ horaReal: withSeconds(time.input.value) });
      for (const input of annotations) {
        if (input.value !== '') body.set(input.name, input.value);
      }
      await writeAndRefresh(current, id, action, key, url, headers, body);
    });
    return form;
  }

  function withSeconds(value) {
    return value.length === 16 ? `${value}:00` : value;
  }

  async function post(url, headers, body, id, action) {
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 30000);
    try {
      const response = await fetch(url, { ...OPTIONS, method: 'POST', headers, body, signal: controller.signal });
      if (response.status === 401 || response.status === 403) {
        return { kind: 'rejected', message: 'No se autorizó el registro. Revisa tu sesión y permisos antes de continuar.' };
      }
      const data = await json(response);
      if (response.status === 200 && data && data.solicitudId === id && data.estatusBitacora === action.state
          && typeof data.horaRealLocal === 'string' && LOCAL_TIME.test(data.horaRealLocal)
          && withSeconds(data.horaRealLocal) === withSeconds(body.get('horaReal'))) {
        return { kind: 'confirmed', message: `Se registró la ${action.label}.` };
      }
      if (data && data.resultadoIncierto === false) {
        if (response.status === 400) return { kind: 'rejected', message: 'Los datos no son válidos o la hora no cumple las reglas de la bitácora. No se registró la operación.' };
        if (response.status === 404) return { kind: 'rejected', message: 'La reserva no está disponible para esta operación.' };
        if (response.status === 409) return { kind: 'rejected', message: 'No se registró la operación. Consulta el estado actualizado de la bitácora.' };
      }
      return UNKNOWN;
    } catch (_) {
      return UNKNOWN;
    } finally {
      clearTimeout(timer);
    }
  }

  async function writeAndRefresh(current, id, action, key, url, headers, body) {
    writing = true;
    consult.disabled = true;
    invalidate();
    const version = generation;
    status.textContent = 'Guardando…';
    writeStatus.textContent = '';
    const outcome = await post(url, headers, body, id, action);
    if (outcome.kind !== 'rejected') blocked.add(key);
    writeStatus.textContent = outcome.message;
    const visibleMonth = () => generation === version && monthInput.value === current.month;
    if (visibleMonth()) status.textContent = 'Actualizando la bitácora con una nueva consulta…';
    const refreshed = await readMonth(current.month, new AbortController());
    writing = false;
    consult.disabled = false;
    if (visibleMonth()) {
      showRead(refreshed, current.month, version);
      if (refreshed.error) status.textContent += ' Vuelve a consultar antes de realizar otra operación.';
    } else {
      status.textContent = 'Consulta el mes seleccionado para ver sus reservas.';
      if (refreshed.error) writeStatus.textContent += ' Tampoco se pudo verificar el mes de la operación; consúltalo antes de hacer otro registro.';
    }
  }
})();
