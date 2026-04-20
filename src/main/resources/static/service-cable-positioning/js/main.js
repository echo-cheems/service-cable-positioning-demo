(async () => {
  const APP_BOOTSTRAP = await window.loadBootstrapData();
  const BASE = APP_BOOTSTRAP.prefix || "/service-cable-positioning";
  const cables = APP_BOOTSTRAP.cables || [];
  const tags = APP_BOOTSTRAP.tags || [];
  const SYNC_KEY = 'service-cable-positioning-sync';

  const USE_IMAGE_OVERLAY = !!APP_BOOTSTRAP.use_image_overlay;
  const MAP_BOUNDS = APP_BOOTSTRAP.map_bounds || null;
  const map = L.map('map', {
    preferCanvas: true,
    zoomSnap: 0.5,
    zoomDelta: 0.5
  });
  const canvasRenderer = L.canvas({ padding: 0.5 });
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

  const cableLayerGroup = L.featureGroup().addTo(map);
  const tagLayerGroup = L.featureGroup();
  const toggleCables = document.getElementById('toggleCables');
  const toggleTags = document.getElementById('toggleTags');
  const fitAllBtn = document.getElementById('fitAllBtn');
  const TAG_VISIBILITY_ZOOM = 16;

  const cableListDiv = document.getElementById('cable-list');
  const detailsDiv = document.getElementById('details');
  const searchInput = document.getElementById('searchInput');
  const toastEl = document.getElementById('toast');
  let toastTimer = null;
  let lastSyncToken = null;
  let pendingSyncReload = null;

  const segmentItems = [];
  const segmentById = Object.create(null);
  const segmentLayers = Object.create(null);
  const segmentBounds = Object.create(null);
  const segmentTags = Object.create(null);
  const tagMarkers = Object.create(null);
  const tagByLocationId = Object.create(null);
  let tagMarkersBuilt = false;
  let allBounds = null;

  let currentSegmentId = null;
  let currentLocationId = null;
  let lastSegmentId = null;
  let lastLocationId = null;

  function showToast(message) {
    if (!toastEl) return;
    toastEl.textContent = message;
    toastEl.classList.add('show');
    if (toastTimer) clearTimeout(toastTimer);
    toastTimer = setTimeout(() => {
      toastEl.classList.remove('show');
    }, 1600);
  }

  function normalizeSearchText(value) {
    return String(value || '')
      .toLowerCase()
      .replace(/[\s\-_/|()[\]{}.,，。:：]+/g, '');
  }

  function buildSearchVariants(value) {
    const normalized = normalizeSearchText(value);
    if (!normalized) return [];
    const variants = new Set([normalized]);
    const stripped = normalized.replace(/变电站|中心站|站内|光缆|干线|备用通道/g, '');
    if (stripped) variants.add(stripped);
    return Array.from(variants).filter(Boolean);
  }

  function buildSearchTokens(value) {
    const raw = String(value || '').toLowerCase().trim();
    if (!raw) return [];
    return raw.split(/[\s\-_/|()[\]{}.,，。:：]+/).filter(Boolean);
  }

  function matchesAllTokens(fields, rawQuery) {
    const normalizedFields = fields.flatMap((field) => buildSearchVariants(field)).filter(Boolean);
    const normalizedJoined = normalizedFields.join('');
    const tokens = buildSearchTokens(rawQuery);
    if (!tokens.length) return false;
    return tokens.every((token) => {
      const tokenVariants = buildSearchVariants(token);
      return tokenVariants.some((normalizedToken) =>
        normalizedFields.some((field) => field.includes(normalizedToken)) || normalizedJoined.includes(normalizedToken)
      );
    });
  }

  function scoreFieldMatch(fieldValue, queryValue, weight) {
    const fields = buildSearchVariants(fieldValue);
    const queries = buildSearchVariants(queryValue);
    let best = 0;
    fields.forEach((field) => {
      queries.forEach((query) => {
        if (!field || !query) return;
        if (field === query) {
          best = Math.max(best, weight + 1200);
          return;
        }
        if (field.startsWith(query)) {
          best = Math.max(best, weight + 700);
          return;
        }
        const index = field.indexOf(query);
        if (index >= 0) {
          best = Math.max(best, weight + Math.max(200, 500 - index * 5));
        }
      });
    });
    return best;
  }

  function scoreTokenMatch(fields, rawQuery, weight) {
    if (!matchesAllTokens(fields, rawQuery)) return 0;
    const tokens = buildSearchTokens(rawQuery);
    const normalizedFields = fields.map((field) => normalizeSearchText(field)).filter(Boolean);
    let score = weight;
    tokens.forEach((token) => {
      const normalizedToken = normalizeSearchText(token);
      normalizedFields.forEach((field) => {
        if (field === normalizedToken) score += 120;
        else if (field.startsWith(normalizedToken)) score += 80;
        else if (field.includes(normalizedToken)) score += 40;
      });
    });
    return score;
  }

  function scoreSegment(segment, rawQuery) {
    const normalizedQuery = normalizeSearchText(rawQuery);
    const isRegionLikeQuery = normalizedQuery.length <= 4 || /区|站/.test(rawQuery);
    let score = 0;
    score = Math.max(score, scoreFieldMatch(segment.id, rawQuery, 5000));
    score = Math.max(score, scoreFieldMatch(segment.cableId, rawQuery, 4200));
    score = Math.max(score, scoreFieldMatch(segment.name, rawQuery, 4800));
    score = Math.max(score, scoreFieldMatch(segment.cableName, rawQuery, 4300));
    score = Math.max(score, scoreFieldMatch(segment.code, rawQuery, 4600));
    score = Math.max(score, scoreFieldMatch(segment.region, rawQuery, isRegionLikeQuery ? 5200 : 3900));
    score = Math.max(score, scoreFieldMatch(`${segment.cableName}${segment.name}`, rawQuery, 4100));
    score = Math.max(score, scoreFieldMatch(`${segment.region}${segment.cableName}`, rawQuery, 4500));
    score = Math.max(score, scoreTokenMatch([
      segment.id,
      segment.cableId,
      segment.name,
      segment.cableName,
      segment.code,
      segment.region,
      segment.type,
      segment.status,
      `${segment.cableName} ${segment.name}`
    ], rawQuery, 3000));
    return score;
  }

  function scoreTag(tag, rawQuery) {
    let score = 0;
    score = Math.max(score, scoreFieldMatch(tag.tagId, rawQuery, 5200));
    score = Math.max(score, scoreFieldMatch(tag.locationId, rawQuery, 4400));
    score = Math.max(score, scoreFieldMatch(tag.name, rawQuery, 5000));
    score = Math.max(score, scoreFieldMatch(tag.info, rawQuery, 2500));
    score = Math.max(score, scoreTokenMatch([
      tag.tagId,
      tag.locationId,
      tag.name,
      tag.info,
      tag.segmentId,
      tag.cableId
    ], rawQuery, 3200));
    return score;
  }

  function findBestMatch(items, scorer, rawQuery, tieBreaker = null) {
    let bestItem = null;
    let bestScore = 0;
    items.forEach((item) => {
      const score = scorer(item, rawQuery);
      if (score > bestScore) {
        bestScore = score;
        bestItem = item;
      } else if (score > 0 && score === bestScore && bestItem && tieBreaker && tieBreaker(item, bestItem, rawQuery) < 0) {
        bestItem = item;
      }
    });
    return { item: bestItem, score: bestScore };
  }

  function collectMatches(items, scorer, rawQuery, tieBreaker = null) {
    return items
      .map((item) => ({ item, score: scorer(item, rawQuery) }))
      .filter((entry) => entry.score > 0)
      .sort((a, b) => {
        if (b.score !== a.score) return b.score - a.score;
        if (tieBreaker) return tieBreaker(a.item, b.item, rawQuery);
        return 0;
      });
  }

  function compareSegmentTieBreaker(candidate, current, rawQuery) {
    const candidateRegionScore = scoreFieldMatch(candidate.region, rawQuery, 1000);
    const currentRegionScore = scoreFieldMatch(current.region, rawQuery, 1000);
    if (candidateRegionScore !== currentRegionScore) return currentRegionScore - candidateRegionScore;

    const candidateCableScore = scoreFieldMatch(candidate.cableName, rawQuery, 1000);
    const currentCableScore = scoreFieldMatch(current.cableName, rawQuery, 1000);
    if (candidateCableScore !== currentCableScore) return currentCableScore - candidateCableScore;

    const candidateNameScore = scoreFieldMatch(candidate.name, rawQuery, 1000);
    const currentNameScore = scoreFieldMatch(current.name, rawQuery, 1000);
    if (candidateNameScore !== currentNameScore) return currentNameScore - candidateNameScore;

    if ((candidate.tagCount || 0) !== (current.tagCount || 0)) {
      return (current.tagCount || 0) - (candidate.tagCount || 0);
    }
    if ((candidate.orderIndex || 0) !== (current.orderIndex || 0)) {
      return (candidate.orderIndex || 0) - (current.orderIndex || 0);
    }
    return (candidate.id || 0) - (current.id || 0);
  }

  function scheduleSyncReload() {
    if (pendingSyncReload) return;
    pendingSyncReload = window.setTimeout(() => {
      window.location.reload();
    }, 120);
  }

  window.addEventListener('storage', (event) => {
    if (event.key !== SYNC_KEY || !event.newValue || event.newValue === lastSyncToken) {
      return;
    }
    lastSyncToken = event.newValue;
    scheduleSyncReload();
  });

  cables.forEach((cable) => {
    const segments = Array.isArray(cable.segments) ? cable.segments.slice() : [];
    segments.sort((a, b) => Number(a.order_index || 0) - Number(b.order_index || 0));
    segments.forEach((segment) => {
      const item = {
        id: Number(segment.id),
        cableId: Number(cable.id),
        cableName: cable.name || '',
        code: cable.code || '',
        region: cable.region || '',
        type: cable.type || '',
        cableStatus: cable.status || '',
        name: segment.name || cable.name || '',
        status: segment.status || cable.status || '',
        orderIndex: Number(segment.order_index || 0),
        geometry: Array.isArray(segment.geometry) ? segment.geometry : []
      };
      segmentItems.push(item);
      segmentById[item.id] = item;
    });
  });

  segmentItems.sort((a, b) => {
    if (a.cableId !== b.cableId) return a.cableId - b.cableId;
    if (a.orderIndex !== b.orderIndex) return a.orderIndex - b.orderIndex;
    return a.id - b.id;
  });

  tags.forEach((tag) => {
    tagByLocationId[tag.locationId] = tag;
    if (!segmentTags[tag.segmentId]) segmentTags[tag.segmentId] = [];
    segmentTags[tag.segmentId].push(tag);
  });

  segmentItems.forEach((segment) => {
    segment.tagCount = (segmentTags[segment.id] || []).length;
  });

  segmentItems.forEach((segment) => {
    const latlngs = (segment.geometry || []).map((point) => [point.lat, point.lng]);
    if (latlngs.length < 2) return;
    const polyline = L.polyline(latlngs, {
      color: '#2563eb',
      weight: 3,
      renderer: canvasRenderer
    }).addTo(cableLayerGroup);
    if (!segmentLayers[segment.id]) segmentLayers[segment.id] = [];
    segmentLayers[segment.id].push(polyline);

    const bounds = polyline.getBounds();
    segmentBounds[segment.id] = segmentBounds[segment.id]
      ? segmentBounds[segment.id].extend(bounds)
      : bounds;
    allBounds = allBounds ? allBounds.extend(bounds) : bounds;

    polyline.on('click', () => selectSegment(segment.id));
  });

  function ensureTagMarkersBuilt() {
    if (tagMarkersBuilt) return;
    tags.forEach((tag) => {
      const marker = L.circleMarker([tag.lat, tag.lng], {
        radius: 4,
        color: '#0ea5e9',
        fillColor: '#0ea5e9',
        fillOpacity: 0.9,
        renderer: canvasRenderer
      }).addTo(tagLayerGroup);
      marker.bindTooltip(`EPC: ${tag.name}`, { permanent: false, direction: 'top' });
      marker.on('click', (event) => {
        L.DomEvent.stopPropagation(event);
        selectTag(tag.locationId);
      });
      tagMarkers[tag.locationId] = marker;
    });
    tagMarkersBuilt = true;
  }

  function updateCableLayerVisibility() {
    if (!toggleCables || toggleCables.checked) {
      if (!map.hasLayer(cableLayerGroup)) map.addLayer(cableLayerGroup);
    } else if (map.hasLayer(cableLayerGroup)) {
      map.removeLayer(cableLayerGroup);
    }
  }

  function updateTagLayerVisibility() {
    if (!toggleTags || !toggleTags.checked) {
      if (map.hasLayer(tagLayerGroup)) map.removeLayer(tagLayerGroup);
      return;
    }
    const shouldShow = USE_IMAGE_OVERLAY || map.getZoom() >= TAG_VISIBILITY_ZOOM;
    if (shouldShow) {
      ensureTagMarkersBuilt();
      if (!map.hasLayer(tagLayerGroup)) map.addLayer(tagLayerGroup);
    } else if (map.hasLayer(tagLayerGroup)) {
      map.removeLayer(tagLayerGroup);
    }
  }

  if (toggleCables) toggleCables.addEventListener('change', updateCableLayerVisibility);
  if (toggleTags) toggleTags.addEventListener('change', updateTagLayerVisibility);
  if (fitAllBtn) fitAllBtn.addEventListener('click', () => {
    if (allBounds) map.fitBounds(allBounds.pad(0.1));
  });
  map.on('zoomend', updateTagLayerVisibility);
  updateCableLayerVisibility();
  updateTagLayerVisibility();

  if (allBounds) {
    map.fitBounds(allBounds.pad(0.1));
  }

  const DEFAULT_SEGMENT_STYLE = { color: '#2563eb', weight: 3 };
  const HIGHLIGHT_SEGMENT_STYLE = { color: '#f97316', weight: 5 };
  const DEFAULT_TAG_STYLE = { radius: 4, color: '#0ea5e9', fillColor: '#0ea5e9', fillOpacity: 0.9 };
  const HIGHLIGHT_TAG_STYLE = { radius: 6, color: '#dc2626', fillColor: '#dc2626', fillOpacity: 0.95 };

  function resetSegmentStyle(segmentId) {
    (segmentLayers[segmentId] || []).forEach((polyline) => polyline.setStyle(DEFAULT_SEGMENT_STYLE));
  }

  function resetTagStyle(locationId) {
    ensureTagMarkersBuilt();
    const marker = tagMarkers[locationId];
    if (marker) marker.setStyle(DEFAULT_TAG_STYLE);
  }

  function resetStyles() {
    Object.values(segmentLayers).forEach((lines) => {
      lines.forEach((polyline) => polyline.setStyle(DEFAULT_SEGMENT_STYLE));
    });
    Object.values(tagMarkers).forEach((marker) => marker.setStyle(DEFAULT_TAG_STYLE));
  }

  function highlightSegment(segmentId) {
    (segmentLayers[segmentId] || []).forEach((polyline) => polyline.setStyle(HIGHLIGHT_SEGMENT_STYLE));
  }

  function highlightTag(locationId) {
    ensureTagMarkersBuilt();
    const marker = tagMarkers[locationId];
    if (marker) marker.setStyle(HIGHLIGHT_TAG_STYLE);
  }

  function focusSegmentOnMap(segmentId) {
    const bounds = segmentBounds[segmentId];
    if (!bounds || !bounds.isValid()) return false;

    map.fitBounds(bounds.pad(0.25), {
      animate: true,
      duration: 0.35,
      maxZoom: USE_IMAGE_OVERLAY ? undefined : 17
    });
    map.panTo(bounds.getCenter(), {
      animate: true,
      duration: 0.25
    });
    return true;
  }

  function buildSegmentLatlngsFromPayload(data) {
    const tagsForSegment = Array.isArray(data.tags) ? data.tags.slice() : [];
    tagsForSegment.sort((a, b) => {
      const ra = Number.isFinite(Number(a.position_ratio)) ? Number(a.position_ratio) : Number.POSITIVE_INFINITY;
      const rb = Number.isFinite(Number(b.position_ratio)) ? Number(b.position_ratio) : Number.POSITIVE_INFINITY;
      if (ra !== rb) return ra - rb;
      return Number(a.tag_id || 0) - Number(b.tag_id || 0);
    });
    const orderedTagLatlngs = tagsForSegment
      .filter((tag) => Number.isFinite(Number(tag.lat)) && Number.isFinite(Number(tag.lng)))
      .map((tag) => [Number(tag.lat), Number(tag.lng)]);

    const points = Array.isArray(data.points) ? data.points : [];
    const pointLatlngs = points
      .filter((point) => Number.isFinite(Number(point.lat)) && Number.isFinite(Number(point.lng)))
      .map((point) => [Number(point.lat), Number(point.lng)]);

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

  async function ensureSegmentGeometryLoaded(segmentId) {
    const segment = segmentById[segmentId];
    if (!segment) return false;

    try {
      const res = await fetch(`${BASE}/api/segment/${segmentId}`, { cache: 'no-store' });
      if (!res.ok) return false;
      const data = await res.json();
      const latlngs = buildSegmentLatlngsFromPayload(data);
      if (latlngs.length < 2) return false;

      segment.geometry = latlngs.map(([lat, lng]) => ({ lat, lng }));
      const existingLines = segmentLayers[segment.id] || [];
      if (existingLines.length) {
        existingLines.forEach((polyline) => {
          polyline.setLatLngs(latlngs);
        });
      } else {
        const polyline = L.polyline(latlngs, {
          color: '#2563eb',
          weight: 3,
          renderer: canvasRenderer
        }).addTo(cableLayerGroup);
        polyline.on('click', () => selectSegment(segment.id));
        segmentLayers[segment.id] = [polyline];
      }

      const bounds = L.latLngBounds(latlngs);
      segmentBounds[segment.id] = bounds;
      allBounds = null;
      Object.keys(segmentBounds).forEach((key) => {
        const segmentBound = segmentBounds[key];
        if (!segmentBound) return;
        allBounds = allBounds ? allBounds.extend(segmentBound) : L.latLngBounds(segmentBound);
      });
      return true;
    } catch (_) {
      return false;
    }
  }

  function renderCableList(list) {
    cableListDiv.innerHTML = '';
    const fragment = document.createDocumentFragment();
    list.forEach((segment) => {
      const div = document.createElement('div');
      div.className = 'cable-item';
      div.dataset.segmentId = segment.id;
      div.innerHTML = `<div class="title">${segment.cableName}</div>`;
      fragment.appendChild(div);
    });
    cableListDiv.appendChild(fragment);
    updateCableListActive();
  }

  function updateCableListActive() {
    const items = cableListDiv.querySelectorAll('.cable-item');
    items.forEach((item) => {
      item.classList.toggle('active', Number(item.dataset.segmentId) === currentSegmentId);
    });
    if (currentSegmentId) {
      const active = cableListDiv.querySelector(`.cable-item[data-segment-id="${currentSegmentId}"]`);
      if (active) active.scrollIntoView({ block: 'nearest' });
    }
  }

  cableListDiv.addEventListener('click', (event) => {
    const item = event.target.closest('.cable-item');
    if (!item) return;
    selectSegment(Number(item.dataset.segmentId));
  });

  function renderSegmentDetails(segmentId) {
    const segment = segmentById[segmentId];
    if (!segment) {
      detailsDiv.innerHTML = `<p style="color:#6b7280;margin:0;">璇烽€夋嫨涓€鏉″厜缂嗘垨鏍囩鏌ョ湅璇︾粏淇℃伅銆?/p>`;
      return;
    }
    const tagsForSegment = segmentTags[segmentId] || [];
    let html = '';
    html += `<h3 style="margin:0 0 4px 0;font-size:14px;">光缆段详情</h3>`;
    html += `<p style="margin:0 0 4px 0;font-size:13px;">
               <strong>${segment.cableName} / ${segment.name}</strong><br>
               段ID: ${segment.id} | 光缆ID: ${segment.cableId}<br>
               编码: ${segment.code || '-'} | 状态: ${segment.status || '-'}<br>
               区域: ${segment.region || '-'} | 类型: ${segment.type || '-'}
             </p>`;
    html += `<h4 style="margin:6px 0 4px 0;font-size:13px;">标签列表</h4>`;
    if (!tagsForSegment.length) {
      html += `<p style="margin:0;font-size:12px;color:#6b7280;">该光缆段暂无标签。</p>`;
    } else {
      html += `<table class="tag-table">
        <thead>
          <tr>
            <th>标签ID</th>
            <th>EPC</th>
            <th>经纬度</th>
            <th>时间</th>
          </tr>
        </thead>
        <tbody>`;
      tagsForSegment.forEach((tag) => {
        html += `
          <tr data-location-id="${tag.locationId}">
            <td>${tag.tagId}</td>
            <td>${tag.name}</td>
            <td>${tag.lat.toFixed(6)}, ${tag.lng.toFixed(6)}</td>
            <td>${tag.info || ''}</td>
          </tr>
        `;
      });
      html += `</tbody></table>`;
    }
    detailsDiv.innerHTML = html;
    updateTagTableActive();
  }

  function updateTagTableActive() {
    const rows = detailsDiv.querySelectorAll('tr[data-location-id]');
    rows.forEach((row) => {
      row.classList.toggle('active', Number(row.getAttribute('data-location-id')) === currentLocationId);
    });
  }

  detailsDiv.addEventListener('click', (event) => {
    const row = event.target.closest('tr[data-location-id]');
    if (!row) return;
    selectTag(Number(row.getAttribute('data-location-id')));
  });

  async function selectSegment(segmentId) {
    const segment = segmentById[segmentId];
    if (!segment) return;
    await ensureSegmentGeometryLoaded(segmentId);
    if (lastSegmentId && lastSegmentId !== segmentId) {
      resetSegmentStyle(lastSegmentId);
    }
    if (lastLocationId) {
      resetTagStyle(lastLocationId);
      lastLocationId = null;
    }
    currentSegmentId = segmentId;
    currentLocationId = null;
    highlightSegment(segmentId);
    lastSegmentId = segmentId;
    if (!focusSegmentOnMap(segmentId)) {
      showToast("无法定位该线段，地图上暂无有效几何。");
    }
    renderSegmentDetails(segmentId);
    updateCableListActive();
  }

  async function selectTag(locationId) {
    const tag = tagByLocationId[locationId];
    if (!tag) return;
    ensureTagMarkersBuilt();
    if (!map.hasLayer(tagLayerGroup)) {
      map.addLayer(tagLayerGroup);
    }
    if (toggleTags) {
      toggleTags.checked = true;
    }
    if (lastLocationId && lastLocationId !== locationId) {
      resetTagStyle(lastLocationId);
    }
    await selectSegment(Number(tag.segmentId));
    currentLocationId = locationId;
    highlightTag(locationId);
    lastLocationId = locationId;
    map.setView([tag.lat, tag.lng], 16);
    updateTagTableActive();
  }

  function resetSelection() {
    resetStyles();
    currentSegmentId = null;
    currentLocationId = null;
    lastSegmentId = null;
    lastLocationId = null;
    detailsDiv.innerHTML = `<p style="color:#6b7280;margin:0;">璇烽€夋嫨涓€鏉″厜缂嗘垨鏍囩鏌ョ湅璇︾粏淇℃伅銆?/p>`;
    if (allBounds) map.fitBounds(allBounds.pad(0.1));
    updateCableListActive();
  }

  function doSearch() {
    const query = searchInput.value.trim();
    if (!query) {
      renderCableList(segmentItems);
      resetSelection();
      return;
    }

    const segmentMatches = collectMatches(segmentItems, scoreSegment, query, compareSegmentTieBreaker);
    const tagMatches = collectMatches(tags, scoreTag, query);
    const relatedSegments = [];
    const seenSegmentIds = new Set();

    segmentMatches.forEach(({ item }) => {
      if (!seenSegmentIds.has(item.id)) {
        seenSegmentIds.add(item.id);
        relatedSegments.push(item);
      }
    });

    tagMatches.forEach(({ item }) => {
      const segment = segmentById[Number(item.segmentId)];
      if (segment && !seenSegmentIds.has(segment.id)) {
        seenSegmentIds.add(segment.id);
        relatedSegments.push(segment);
      }
    });

    if (relatedSegments.length) {
      renderCableList(relatedSegments);
      const bestSegmentScore = segmentMatches[0] ? segmentMatches[0].score : 0;
      const bestTagScore = tagMatches[0] ? tagMatches[0].score : 0;
      if (tagMatches[0] && bestTagScore > bestSegmentScore) {
        selectTag(tagMatches[0].item.locationId);
      } else {
        selectSegment(relatedSegments[0].id);
      }
      return;
    }

    showToast("未找到相关光缆或标签");
  }

  document.getElementById('searchBtn').addEventListener('click', doSearch);
  document.getElementById('resetBtn').addEventListener('click', () => {
    searchInput.value = '';
    doSearch();
  });
  searchInput.addEventListener('keydown', (event) => {
    if (event.key === 'Enter') doSearch();
  });

  renderCableList(segmentItems);

  function renderSegmentDetails(segmentId) {
    const segment = segmentById[segmentId];
    if (!segment) {
      detailsDiv.innerHTML = `<p style="color:#6b7280;margin:0;">请选择一条光缆查看详情。</p>`;
      return;
    }
    const tagsForSegment = segmentTags[segmentId] || [];
    let html = '';
    html += `<h3 style="margin:0 0 4px 0;font-size:14px;">光缆详情</h3>`;
    html += `<p style="margin:0 0 4px 0;font-size:13px;"><strong>${segment.cableName}</strong></p>`;
    html += `<h4 style="margin:6px 0 4px 0;font-size:13px;">标签列表</h4>`;
    if (!tagsForSegment.length) {
      html += `<p style="margin:0;font-size:12px;color:#6b7280;">暂无标签数据。</p>`;
    } else {
      html += `<table class="tag-table">
        <thead>
          <tr>
            <th>标签ID</th>
            <th>EPC</th>
            <th>经度</th>
            <th>纬度</th>
            <th>时间戳</th>
          </tr>
        </thead>
        <tbody>`;
      tagsForSegment.forEach((tag) => {
        html += `
          <tr data-location-id="${tag.locationId}">
            <td>${tag.tagId}</td>
            <td>${tag.name}</td>
            <td>${tag.lng.toFixed(6)}</td>
            <td>${tag.lat.toFixed(6)}</td>
            <td>${tag.info || ''}</td>
          </tr>
        `;
      });
      html += `</tbody></table>`;
    }
    detailsDiv.innerHTML = html;
    updateTagTableActive();
  }
})();
