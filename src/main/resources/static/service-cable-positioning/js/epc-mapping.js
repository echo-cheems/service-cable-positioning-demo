(function () {
  const state = {
    cables: [],
    filtered: []
  };

  const elements = {
    fileInput: document.getElementById("fileInput"),
    uploadBtn: document.getElementById("uploadBtn"),
    reloadBtn: document.getElementById("reloadBtn"),
    searchInput: document.getElementById("searchInput"),
    cableCount: document.getElementById("cableCount"),
    tagCount: document.getElementById("tagCount"),
    tableScroll: document.getElementById("tableScroll"),
    status: document.getElementById("status")
  };

  function setStatus(message, type) {
    if (!elements.status) {
      return;
    }
    elements.status.textContent = message || "";
    elements.status.className = "status" + (type ? " " + type : "");
  }

  function escapeHtml(value) {
    return String(value == null ? "" : value)
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;")
      .replace(/'/g, "&#39;");
  }

  function renderTable() {
    if (!elements.tableScroll) {
      return;
    }

    if (!state.filtered.length) {
      elements.tableScroll.innerHTML = '<div class="empty">没有可显示的数据，请上传 Excel 或调整筛选条件。</div>';
      return;
    }

    const rows = state.filtered.map(function (item) {
      const epcList = (item.epcs || []).map(function (epc) {
        return "<li>" + escapeHtml(epc) + "</li>";
      }).join("");

      return [
        "<tr>",
        "<td>" + escapeHtml(item.cable_name || "") + "</td>",
        "<td>" + (item.tag_count || 0) + "</td>",
        "<td><ol class=\"epc-list\">" + epcList + "</ol></td>",
        "</tr>"
      ].join("");
    }).join("");

    elements.tableScroll.innerHTML = [
      "<table>",
      "<thead><tr><th style=\"width:32%;\">光缆名称</th><th style=\"width:90px;\">EPC总数</th><th>EPC列表</th></tr></thead>",
      "<tbody>", rows, "</tbody>",
      "</table>"
    ].join("");
  }

  function applyFilter() {
    const keyword = ((elements.searchInput && elements.searchInput.value) || "").trim().toLowerCase();
    if (!keyword) {
      state.filtered = state.cables.slice();
      renderTable();
      return;
    }

    state.filtered = state.cables.filter(function (item) {
      const cableName = String(item.cable_name || "").toLowerCase();
      if (cableName.indexOf(keyword) >= 0) {
        return true;
      }
      return (item.epcs || []).some(function (epc) {
        return String(epc || "").toLowerCase().indexOf(keyword) >= 0;
      });
    });
    renderTable();
  }

  function updateSummary(payload) {
    const cables = Array.isArray(payload.cables) ? payload.cables : [];
    state.cables = cables;
    if (elements.cableCount) {
      elements.cableCount.textContent = String(payload.cable_count || cables.length || 0);
    }
    if (elements.tagCount) {
      elements.tagCount.textContent = String(payload.tag_count || 0);
    }
    applyFilter();
  }

  function loadMappings() {
    setStatus("正在加载映射数据...");
    return fetch("./api/epc-mappings")
      .then(function (response) {
        if (!response.ok) {
          throw new Error("加载失败");
        }
        return response.json();
      })
      .then(function (payload) {
        updateSummary(payload);
        setStatus("映射数据已更新。", "success");
      })
      .catch(function (error) {
        if (elements.tableScroll) {
          elements.tableScroll.innerHTML = '<div class="empty">加载失败，请检查后端服务。</div>';
        }
        setStatus(error.message || "加载失败", "error");
      });
  }

  function uploadFile() {
    const file = elements.fileInput && elements.fileInput.files && elements.fileInput.files[0];
    if (!file) {
      setStatus("请先选择 Excel 文件。", "error");
      return;
    }

    const formData = new FormData();
    formData.append("file", file);
    if (elements.uploadBtn) {
      elements.uploadBtn.disabled = true;
    }
    setStatus("正在上传并解析 Excel...");

    fetch("./api/epc-mappings/upload", {
      method: "POST",
      body: formData
    })
      .then(function (response) {
        return response.json().then(function (payload) {
          if (!response.ok || payload.ok === false) {
            throw new Error(payload.error || "上传失败");
          }
          return payload;
        });
      })
      .then(function (payload) {
        updateSummary(payload);
        setStatus("上传成功。", "success");
      })
      .catch(function (error) {
        setStatus(error.message || "上传失败", "error");
      })
      .finally(function () {
        if (elements.uploadBtn) {
          elements.uploadBtn.disabled = false;
        }
      });
  }

  if (elements.uploadBtn) {
    elements.uploadBtn.addEventListener("click", uploadFile);
  }
  if (elements.reloadBtn) {
    elements.reloadBtn.addEventListener("click", loadMappings);
  }
  if (elements.searchInput) {
    elements.searchInput.addEventListener("input", applyFilter);
  }

  loadMappings();
})();
