(async () => {
  const APP_BOOTSTRAP = await window.loadBootstrapData();
  const BASE = APP_BOOTSTRAP.prefix || "/service-cable-positioning";
  const bgCables = APP_BOOTSTRAP.cables || [];
  let bgTags = APP_BOOTSTRAP.tags || [];

  let cables = [];
  let currentSegmentId = null;
  let currentTagLocationId = null;
  let splitMode = false;
  let currentTagList = [];

  const cableTreeDiv = document.getElementById('cable-tree');
  const uploadExcelInput = document.getElementById('uploadExcelInput');
  const uploadExcelBtn = document.getElementById('uploadExcelBtn');
  const segmentBasicP = document.getElementById('segment-basic');
  const segmentNameInput = document.getElementById('segmentNameInput');
  const saveSegmentBtn = document.getElementById('saveSegmentBtn');
  const splitSegmentBtn = document.getElementById('splitSegmentBtn');
  const cancelSplitBtn = document.getElementById('cancelSplitBtn');
  const splitStatusDiv = document.getElementById('splitStatus');
  const tagTableContainer = document.getElementById('tag-table-container');

  const tagEpcInput = document.getElementById('tagEpcInput');
  const tagTimeInput = document.getElementById('tagTimeInput');
  const tagLatInput = document.getElementById('tagLatInput');
  const tagLngInput = document.getElementById('tagLngInput');
  const saveTagBtn = document.getElementById('saveTagBtn');
  const toastEl = document.getElementById('toast');
  let toastTimer = null;
  const SYNC_KEY = 'service-cable-positioning-sync';
  let saveSegmentPending = false;
  let splitPending = false;
  let saveTagPending = false;
  let uploadPending = false;

  function alignUploadFormatLabels() {
    const tagEdit = document.getElementById('tag-edit');
    if (!tagEdit) return;
    const labels = tagEdit.querySelectorAll('label');
    labels.forEach((label) => {
      const target = label.getAttribute('for');
      if (target === 'tagEpcInput') label.textContent = 'EPC';
      if (target === 'tagLngInput') label.textContent = '经度 (lng)';
      if (target === 'tagLatInput') label.textContent = '纬度 (lat)';
      if (target === 'tagTimeInput') label.textContent = '时间戳';
    });
    if (tagEpcInput) tagEpcInput.placeholder = 'EPC码';
    if (tagLngInput) tagLngInput.placeholder = '113.270000';
    if (tagLatInput) tagLatInput.placeholder = '23.130000';
    if (tagTimeInput) tagTimeInput.placeholder = '2026-04-09 20:29:14';
  }

  function showToast(message, isError = null) {
    if (!toastEl) return;
    if (isError === null) {
      isError = /failed|empty|select|missing|invalid|error/i.test(message);
    }
    toastEl.textContent = message;
    toastEl.style.background = isError ? '#7f1d1d' : '#0f172a';
    toastEl.classList.add('show');
    if (toastTimer) clearTimeout(toastTimer);
    toastTimer = setTimeout(() => {
      toastEl.classList.remove('show');
    }, 1800);
  }

  const USE_IMAGE_OVERLAY = !!APP_BOOTSTRAP.use_image_overlay;
  const MAP_BOUNDS = APP_BOOTSTRAP.map_bounds || null;
  const map = L.map('map', {
    preferCanvas: true,
    zoomSnap: 0.5,
    zoomDelta: 0.5
  });
  const canvasRenderer = L.canvas({ padding: 0.5 });
  const _polyline = L.polyline;
  const _circleMarker = L.circleMarker;
  L.polyline = function(latlngs, options) {
    const opts = options ? Object.assign({}, options) : {};
    if (!opts.renderer) opts.renderer = canvasRenderer;
    return _polyline.call(this, latlngs, opts);
  };
  L.circleMarker = function(latlng, options) {
    const opts = options ? Object.assign({}, options) : {};
    if (!opts.renderer) opts.renderer = canvasRenderer;
    return _circleMarker.call(this, latlng, opts);
  };
  if (USE_IMAGE_OVERLAY && MAP_BOUNDS) {
    const bounds = L.latLngBounds(MAP_BOUNDS);
    L.imageOverlay(APP_BOOTSTRAP.map_image_url, bounds).addTo(map);
    map.fitBounds(bounds);
    map.setMaxBounds(bounds.pad(0.1));
  } else {
    map.setView([23.13, 113.27], APP_BOOTSTRAP.offline_zoom || 18);
    L.tileLayer(APP_BOOTSTRAP.tile_url || "/service-cable-positioning/tiles/{z}/{x}/{y}.png", {
      maxZoom: 19,
      minZoom: 3,
      minNativeZoom: APP_BOOTSTRAP.offline_zoom || 18,
      maxNativeZoom: APP_BOOTSTRAP.offline_zoom || 18,
      tms: false,
      attribution: ''
    }).addTo(map);
  }

  const bgCableLayers = {};
  const bgSegmentLayers = {};
  let bgAllBounds = null;

  bgCables.forEach(c => {
    const segments = Array.isArray(c.segments) && c.segments.length
      ? c.segments
      : (c.geometry || []).map((geometry, index) => ({
          id: `${c.id}-${index}`,
          geometry
        }));
    segments.forEach(segment => {
      const geometry = Array.isArray(segment.geometry) ? segment.geometry : [];
      const latlngs = geometry.map(p => [p.lat, p.lng]);
      if (latlngs.length < 2) return;
      const pl = L.polyline(latlngs, { color: '#9ca3af', weight: 2 }).addTo(map);
      if (!bgCableLayers[c.id]) bgCableLayers[c.id] = [];
      bgCableLayers[c.id].push(pl);
      if (segment.id != null) {
        bgSegmentLayers[segment.id] = pl;
        pl.on('click', () => {
          if (Number.isFinite(Number(segment.id))) {
            selectSegment(Number(segment.id));
          }
        });
      }
      const b = pl.getBounds();
      if (!bgAllBounds) bgAllBounds = b;
      else bgAllBounds = bgAllBounds.extend(b);
    });
  });

  const globalTagMarkers = {};

  function normalizeTagRef(tag, fallbackSegmentId = null) {
    const locationId = Number(tag.locationId ?? tag.location_id);
    const segmentId = Number(tag.segmentId ?? tag.segment_id ?? fallbackSegmentId);
    return {
      locationId,
      segmentId,
      lat: Number(tag.lat),
      lng: Number(tag.lng),
      epc: tag.name ?? tag.epc ?? ""
    };
  }

  function notifyIndexPage() {
    try {
      localStorage.setItem(SYNC_KEY, String(Date.now()));
    } catch (_) {
      // ignore storage errors
    }
  }

  function upsertGlobalTagMarker(tagRef) {
    if (!Number.isFinite(tagRef.locationId) || !Number.isFinite(tagRef.lat) || !Number.isFinite(tagRef.lng)) {
      return null;
    }
    let mk = globalTagMarkers[tagRef.locationId];
    if (!mk) {
      mk = L.circleMarker([tagRef.lat, tagRef.lng], {
        radius: 4,
        color: '#0ea5e9',
        fillColor: '#0ea5e9',
        fillOpacity: 0.8
      }).addTo(map);
      mk.on('click', (e) => {
        L.DomEvent.stopPropagation(e);
        if (mk.__tagRef) {
          onGlobalTagClick(mk.__tagRef);
        }
      });
      globalTagMarkers[tagRef.locationId] = mk;
    } else {
      mk.setLatLng([tagRef.lat, tagRef.lng]);
    }
    mk.__tagRef = {
      locationId: tagRef.locationId,
      segmentId: tagRef.segmentId
    };
    mk.bindTooltip(`EPC: ${tagRef.epc}`, {permanent: false, direction: 'top'});
    return mk;
  }

  function syncGlobalTagMarkers(tags, fallbackSegmentId = null) {
    const normalized = (tags || []).map(t => normalizeTagRef(t, fallbackSegmentId))
      .filter(t => Number.isFinite(t.locationId));
    const keepIds = new Set(normalized.map(t => t.locationId));

    Object.keys(globalTagMarkers).forEach(key => {
      const id = Number(key);
      if (!keepIds.has(id)) {
        map.removeLayer(globalTagMarkers[id]);
        delete globalTagMarkers[id];
      }
    });

    normalized.forEach(tagRef => {
      upsertGlobalTagMarker(tagRef);
    });
  }

  function sortTagsByRatio(tags) {
    return (tags || [])
      .filter(t => Number.isFinite(Number(t.lat)) && Number.isFinite(Number(t.lng)))
      .sort((a, b) => {
        const ra = Number.isFinite(Number(a.position_ratio)) ? Number(a.position_ratio) : Number.POSITIVE_INFINITY;
        const rb = Number.isFinite(Number(b.position_ratio)) ? Number(b.position_ratio) : Number.POSITIVE_INFINITY;
        if (ra !== rb) return ra - rb;
        return Number(a.tag_id || 0) - Number(b.tag_id || 0);
      });
  }

  async function refreshBootstrapTagSnapshot() {
    try {
      const res = await fetch(BASE + '/api/bootstrap', { cache: 'no-store' });
      if (!res.ok) return;
      const data = await res.json();
      bgTags = (data && data.tags) || [];
      syncGlobalTagMarkers(bgTags);
    } catch (_) {
      // ignore snapshot refresh failure
    }
  }

  syncGlobalTagMarkers(bgTags);

  if (bgAllBounds) {
    map.fitBounds(bgAllBounds.pad(0.1));
  }

  function resetBgStyles() {
    Object.values(bgCableLayers).forEach(arr => {
      arr.forEach(pl => pl.setStyle({ color: '#9ca3af', weight: 2 }));
    });
  }

  function highlightBgCable(cableId) {
    (bgCableLayers[cableId] || []).forEach(pl => {
      pl.setStyle({ color: '#f59e0b', weight: 4 });
    });
  }

  function highlightBgSegment(segmentId) {
    const layer = bgSegmentLayers[segmentId];
    if (layer) {
      layer.setStyle({ color: '#ea580c', weight: 5 });
    }
  }

  let currentPolyline = null;

  function buildSegmentLatlngs(data) {
    const pts = data.points || [];
    const orderedTagLatlngs = sortTagsByRatio(data.tags).map(t => [t.lat, t.lng]);
    const pointLatlngs = (pts || [])
      .filter(p => Number.isFinite(Number(p.lat)) && Number.isFinite(Number(p.lng)))
      .map(p => [p.lat, p.lng]);

    let latlngs = [];
    if (pointLatlngs.length >= 2 && orderedTagLatlngs.length > 0) {
      latlngs = [pointLatlngs[0], ...orderedTagLatlngs, pointLatlngs[pointLatlngs.length - 1]];
    } else if (orderedTagLatlngs.length >= 2) {
      latlngs = orderedTagLatlngs;
    } else {
      latlngs = pointLatlngs;
    }

    return latlngs.filter((point, index, arr) => {
      if (index === 0) return true;
      const prev = arr[index - 1];
      return point[0] !== prev[0] || point[1] !== prev[1];
    });
  }

  function syncSegmentGeometrySnapshot(segmentId, latlngs) {
    if (!Number.isFinite(Number(segmentId)) || latlngs.length < 2) return;

    const layer = bgSegmentLayers[segmentId];
    if (layer) {
      layer.setLatLngs(latlngs);
    }

    const geometry = latlngs.map(([lat, lng]) => ({ lat, lng }));
    bgCables.forEach(cable => {
      const segments = Array.isArray(cable.segments) ? cable.segments : [];
      segments.forEach(segment => {
        if (Number(segment.id) === Number(segmentId)) {
          segment.geometry = geometry;
        }
      });
    });
    cables.forEach(cable => {
      const segments = Array.isArray(cable.segments) ? cable.segments : [];
      segments.forEach(segment => {
        if (Number(segment.id) === Number(segmentId)) {
          segment.geometry = geometry;
        }
      });
    });
  }

  function clearMapLayers() {
    if (currentPolyline) {
      map.removeLayer(currentPolyline);
      currentPolyline = null;
    }
  }

  function setSplitMode(enabled, statusText = "") {
    splitMode = enabled;
    splitStatusDiv.textContent = statusText;
    if (cancelSplitBtn) {
      cancelSplitBtn.hidden = !enabled;
      cancelSplitBtn.disabled = !enabled || splitPending;
    }
    splitSegmentBtn.disabled = splitPending;
  }

  async function submitSplitAt(lat, lng) {
    if (!splitMode || !currentSegmentId || splitPending) return;
    setSplitMode(false);

    splitPending = true;
    splitSegmentBtn.disabled = true;
    if (cancelSplitBtn) cancelSplitBtn.disabled = true;
    try {
      const res = await fetch(BASE + '/api/segment/split', {
        method: 'POST',
        headers: {'Content-Type': 'application/json'},
        body: JSON.stringify({ segment_id: currentSegmentId, lat, lng })
      });
      const data = await res.json();
      if (!data.ok) {
        showToast("Split failed: " + (data.error || 'Unknown error'));
        return;
      }
      showToast("Split succeeded. Reloading latest cable and tag data.");
      notifyIndexPage();
      const selectedSegmentData = data.selected_segment || null;
      const nextSegmentId = data.new_segments && data.new_segments.length
        ? data.new_segments[0].id
        : null;
      await refreshBootstrapTagSnapshot();
      await loadCables();
      if (selectedSegmentData && selectedSegmentData.segment && selectedSegmentData.segment.id) {
        currentSegmentId = selectedSegmentData.segment.id;
        updateSegmentTreeActive();
        updateMapForSegment(selectedSegmentData);
        updateDetailsForSegment(selectedSegmentData);
      } else if (nextSegmentId) {
        await selectSegment(nextSegmentId);
      } else if (currentSegmentId) {
        await selectSegment(currentSegmentId);
      }
    } finally {
      splitPending = false;
      splitSegmentBtn.disabled = false;
      if (cancelSplitBtn) cancelSplitBtn.disabled = true;
    }
  }

  function resetTagMarkerStyles() {
    Object.values(globalTagMarkers).forEach(m => {
      m.setStyle({
        radius: 4,
        color: '#0ea5e9',
        fillColor: '#0ea5e9',
        fillOpacity: 0.8
      });
    });
  }

  function renderCableTree() {
    cableTreeDiv.innerHTML = "";
    cables.forEach(c => {
      const cdiv = document.createElement('div');
      cdiv.className = 'cable-node';

      const header = document.createElement('div');
      header.className = 'cable-header';
      header.textContent = c.name;
      if (c.segments && c.segments.length) {
        header.addEventListener('click', () => {
          selectSegment(c.segments[0].id);
        });
      }
      const meta = document.createElement('span');
      meta.className = 'meta';
      meta.textContent = `(${c.code} | ${c.status} | ${c.region || '-'})`;
      header.appendChild(meta);
      cdiv.appendChild(header);

      const segList = document.createElement('div');
      segList.className = 'segment-list';
      c.segments.forEach(s => {
        const sdiv = document.createElement('div');
        sdiv.className = 'segment-item';
        sdiv.dataset.segmentId = s.id;
        sdiv.textContent = `${s.name} [ID:${s.id}]`;
        sdiv.addEventListener('click', () => {
          selectSegment(s.id);
        });
        segList.appendChild(sdiv);
      });
      cdiv.appendChild(segList);
      cableTreeDiv.appendChild(cdiv);
    });
    updateSegmentTreeActive();
  }

  function updateSegmentTreeActive() {
    const items = cableTreeDiv.querySelectorAll('.segment-item');
    items.forEach(it => {
      it.classList.toggle('active', parseInt(it.dataset.segmentId) === currentSegmentId);
    });
  }

  async function loadCables() {
    const res = await fetch(BASE + '/api/cables', { cache: 'no-store' });
    const data = await res.json();
    cables = (data && data.cables) || [];
    renderCableTree();
  }

  async function uploadTagExcel() {
    if (uploadPending) return;
    const file = uploadExcelInput && uploadExcelInput.files && uploadExcelInput.files[0];
    if (!file) {
      showToast("Please select an Excel file first.");
      return;
    }
    uploadPending = true;
    if (uploadExcelBtn) uploadExcelBtn.disabled = true;
    try {
      const formData = new FormData();
      formData.append('file', file);
      const res = await fetch(BASE + '/api/tag-positions/upload', {
        method: 'POST',
        body: formData
      });
      const data = await res.json();
      if (!res.ok || data.ok === false) {
        showToast("Upload failed: " + ((data && data.error) || 'Unknown error'));
        return;
      }
      showToast("Upload succeeded. Reloading latest database data.");
      notifyIndexPage();
      window.location.reload();
    } catch (error) {
      showToast("Upload failed: " + (error && error.message ? error.message : 'Unknown error'));
    } finally {
      uploadPending = false;
      if (uploadExcelBtn) uploadExcelBtn.disabled = false;
    }
  }

  async function selectSegment(segmentId) {
    const res = await fetch(`${BASE}/api/segment/${segmentId}`, { cache: 'no-store' });
    if (!res.ok) {
      showToast("Segment not found or no longer available. Please reselect.");
      return;
    }
    const data = await res.json();
    currentSegmentId = segmentId;
    setSplitMode(false);
    currentTagLocationId = null;

    updateSegmentTreeActive();
    updateMapForSegment(data);
    updateDetailsForSegment(data);
  }

  function updateMapForSegment(data) {
    clearMapLayers();
    resetTagMarkerStyles();

    const seg = data.segment;
    if (!seg) return;

    resetBgStyles();
    if (seg.cable && seg.cable.id) {
      highlightBgCable(seg.cable.id);
    }
    const latlngs = buildSegmentLatlngs(data);
    syncSegmentGeometrySnapshot(seg.id, latlngs);
    highlightBgSegment(seg.id);
    if (latlngs.length >= 2) {
      currentPolyline = L.polyline(latlngs, { color: '#2563eb', weight: 5 }).addTo(map);
      currentPolyline.on('click', (e) => {
        if (!splitMode) return;
        L.DomEvent.stopPropagation(e);
        submitSplitAt(e.latlng.lat, e.latlng.lng);
      });
      map.fitBounds(currentPolyline.getBounds().pad(0.2));
    }

    (data.tags || []).forEach(t => {
      const mk = upsertGlobalTagMarker(normalizeTagRef(t, seg.id));
      if (mk) {
        mk.setLatLng([t.lat, t.lng]);
        mk.bindTooltip(`EPC: ${t.epc}`, {permanent: false, direction: 'top'});
        mk.setStyle({
          radius: 5,
          color: '#0ea5e9',
          fillColor: '#0ea5e9',
          fillOpacity: 0.9
        });
      }
    });
  }

  function clearTagEditForm() {
    tagEpcInput.value = "";
    tagTimeInput.value = "";
    tagLatInput.value = "";
    tagLngInput.value = "";
  }

  function updateDetailsForSegment(data) {
    const seg = data.segment;
    if (!seg) {
      segmentBasicP.textContent = "Please select a cable segment.";
      segmentNameInput.value = "";
      tagTableContainer.innerHTML = `<p style="font-size:12px;color:#6b7280;margin:0;">No data.</p>`;
      currentTagList = [];
      currentTagLocationId = null;
      clearTagEditForm();
      return;
    }
    const c = seg.cable || {};
    segmentBasicP.innerHTML =
      `Segment ID: ${seg.id}<br>` +
      `Cable: ${c.name || ''} (Code: ${c.code || ''})<br>` +
      `Status: ${seg.status || ''} | Region: ${c.region || '-'} | Length: ${seg.length_m ? seg.length_m.toFixed(1) : '-'}`;
    segmentNameInput.value = seg.name || "";

    const tags = sortTagsByRatio(data.tags);
    currentTagList = tags;
    currentTagLocationId = null;
    clearTagEditForm();

    if (!tags.length) {
      tagTableContainer.innerHTML = `<p style="font-size:12px;color:#6b7280;margin:0;">No tags for this segment.</p>`;
      return;
    }
    let html = `<table class="tag-table">
      <thead>
        <tr>
          <th>标签ID</th>
          <th>EPC</th>
          <th>经纬度</th>
          <th>时间</th>
          <th>相对位置</th>
        </tr>
      </thead>
      <tbody>`;
    tags.forEach(t => {
      html += `
        <tr data-location-id="${t.location_id}">
          <td>${t.tag_id}</td>
          <td>${t.epc}</td>
          <td>${t.lat.toFixed(6)}, ${t.lng.toFixed(6)}</td>
          <td>${t.time_read || ''}</td>
          <td>${t.position_ratio != null ? t.position_ratio.toFixed(3) : ''}</td>
        </tr>
      `;
    });
    html += `</tbody></table>`;
    tagTableContainer.innerHTML = html;

    const rows = tagTableContainer.querySelectorAll('tr[data-location-id]');
    rows.forEach(row => {
      row.addEventListener('click', () => {
        const lid = parseInt(row.getAttribute('data-location-id'));
        selectTagLocation(lid);
      });
    });
  }

  function updateTagRowsActive() {
    const rows = tagTableContainer.querySelectorAll('tr[data-location-id]');
    rows.forEach(r => {
      const lid = parseInt(r.getAttribute('data-location-id'));
      r.classList.toggle('active', lid === currentTagLocationId);
    });
  }

  function selectTagLocation(locationId) {
    currentTagLocationId = locationId;
    const t = currentTagList.find(x => x.location_id === locationId);
    if (!t) return;
    tagEpcInput.value = t.epc || "";
    tagTimeInput.value = t.time_read || "";
    tagLatInput.value = t.lat.toFixed(6);
    tagLngInput.value = t.lng.toFixed(6);
    updateTagRowsActive();

    resetTagMarkerStyles();
    currentTagList.forEach(tag => {
      const mk2 = upsertGlobalTagMarker(normalizeTagRef(tag, currentSegmentId));
      if (mk2) {
        mk2.setStyle({
          radius: 5,
          color: '#0ea5e9',
          fillColor: '#0ea5e9',
          fillOpacity: 0.9
        });
      }
    });
    const mk = globalTagMarkers[locationId];
    if (mk) {
      mk.setStyle({
        radius: 7,
        color: '#dc2626',
        fillColor: '#dc2626',
        fillOpacity: 0.95
      });
      map.setView(mk.getLatLng(), 17);
    }
  }

  async function onGlobalTagClick(gt) {
    if (!gt || !Number.isFinite(Number(gt.segmentId)) || !Number.isFinite(Number(gt.locationId))) {
      return;
    }
    await selectSegment(gt.segmentId);
    selectTagLocation(gt.locationId);
  }

  saveSegmentBtn.addEventListener('click', async () => {
    if (saveSegmentPending) return;
    if (!currentSegmentId) {
      showToast("Please select a segment first.");
      return;
    }
    const name = segmentNameInput.value.trim();
    if (!name) {
      showToast("Name cannot be empty.");
      return;
    }
    saveSegmentPending = true;
    saveSegmentBtn.disabled = true;
    try {
    const res = await fetch(BASE + '/api/segment/update_name', {
      method: 'POST',
      headers: {'Content-Type': 'application/json'},
      body: JSON.stringify({ segment_id: currentSegmentId, name })
    });
    const data = await res.json();
    if (!data.ok) {
      showToast("Save failed: " + (data.error || 'Unknown error'));
      return;
    }
    showToast("Segment name saved.");
    notifyIndexPage();
    await loadCables();
    await selectSegment(currentSegmentId);
    } finally {
      saveSegmentPending = false;
      saveSegmentBtn.disabled = false;
    }
  });

  splitSegmentBtn.addEventListener('click', () => {
    if (!currentSegmentId) {
      showToast("Please select a segment first.");
      return;
    }
    setSplitMode(true, "Split mode: click the latest blue line to choose the split point.");
  });

  if (cancelSplitBtn) {
    cancelSplitBtn.addEventListener('click', () => {
      if (!splitMode || splitPending) return;
      setSplitMode(false);
      showToast("Split cancelled.");
    });
  }

  map.on('click', () => {
    if (!splitMode || splitPending) return;
    showToast("Click the latest blue line to split.", true);
  });


  saveTagBtn.addEventListener('click', async () => {
    if (saveTagPending) return;
    if (!currentSegmentId) {
      showToast("Please select a segment first.");
      return;
    }
    if (!currentTagLocationId) {
      showToast("Please select a tag in the table or on the map first.");
      return;
    }
    const epc = tagEpcInput.value.trim();
    const time_read = tagTimeInput.value.trim();
    const lat = parseFloat(tagLatInput.value);
    const lng = parseFloat(tagLngInput.value);
    if (!epc) {
      showToast("EPC cannot be empty.");
      return;
    }
    if (isNaN(lat) || isNaN(lng)) {
      showToast("Latitude and longitude must be numeric.");
      return;
    }

    saveTagPending = true;
    saveTagBtn.disabled = true;
    try {
    const res = await fetch(BASE + '/api/tag_location/update', {
      method: 'POST',
      headers: {'Content-Type': 'application/json'},
      body: JSON.stringify({
        location_id: currentTagLocationId,
        epc,
        time_read,
        lat,
        lng
      })
    });
    const data = await res.json();
    if (!data.ok) {
      showToast("Save tag failed: " + (data.error || 'Unknown error'));
      return;
    }
    showToast("Tag updated.");
    notifyIndexPage();

    const updatedLocationId = currentTagLocationId;

    const mk = globalTagMarkers[updatedLocationId];
    if (mk) {
      mk.setLatLng([lat, lng]);
      mk.bindTooltip(`EPC: ${epc}`, {permanent: false, direction: 'top'});
      mk.__tagRef = {
        locationId: updatedLocationId,
        segmentId: currentSegmentId
      };
    }
    const bgTag = bgTags.find(t => t.locationId === updatedLocationId);
    if (bgTag) {
      bgTag.lat = lat;
      bgTag.lng = lng;
      bgTag.name = epc;
    }

    await selectSegment(currentSegmentId);
    if (updatedLocationId) {
      selectTagLocation(updatedLocationId);
    }
    } finally {
      saveTagPending = false;
      saveTagBtn.disabled = false;
    }
  });

  function updateDetailsForSegment(data) {
    const seg = data.segment;
    if (!seg) {
      segmentBasicP.textContent = "Please select a cable segment.";
      segmentNameInput.value = "";
      tagTableContainer.innerHTML = `<p style="font-size:12px;color:#6b7280;margin:0;">No data.</p>`;
      currentTagList = [];
      currentTagLocationId = null;
      clearTagEditForm();
      return;
    }
    const c = seg.cable || {};
    segmentBasicP.innerHTML =
      `光缆名称: ${c.name || seg.name || ''}`;
    segmentNameInput.value = seg.name || "";

    const tags = sortTagsByRatio(data.tags);
    currentTagList = tags;
    currentTagLocationId = null;
    clearTagEditForm();

    if (!tags.length) {
      tagTableContainer.innerHTML = `<p style="font-size:12px;color:#6b7280;margin:0;">No tags for this segment.</p>`;
      return;
    }
    let html = `<table class="tag-table">
      <thead>
        <tr>
          <th>光缆名称</th>
          <th>标签ID</th>
          <th>EPC</th>
          <th>经度</th>
          <th>纬度</th>
          <th>时间戳</th>
        </tr>
      </thead>
      <tbody>`;
    tags.forEach(t => {
      const cableName = (c && c.name) || seg.name || '';
      html += `
        <tr data-location-id="${t.location_id}">
          <td>${cableName}</td>
          <td>${t.tag_id}</td>
          <td>${t.epc}</td>
          <td>${t.lng.toFixed(6)}</td>
          <td>${t.lat.toFixed(6)}</td>
          <td>${t.time_read || ''}</td>
        </tr>
      `;
    });
    html += `</tbody></table>`;
    tagTableContainer.innerHTML = html;

    const rows = tagTableContainer.querySelectorAll('tr[data-location-id]');
    rows.forEach(row => {
      row.addEventListener('click', () => {
        const lid = parseInt(row.getAttribute('data-location-id'));
        selectTagLocation(lid);
      });
    });
  }

  if (uploadExcelBtn) {
    uploadExcelBtn.addEventListener('click', uploadTagExcel);
  }

  (async function init() {
    alignUploadFormatLabels();
    await loadCables();
  })();
})();
