/*
 * GuilinAI Agent 工作台前端逻辑
 *
 * 设计目标：
 * 1. 直接调用当前后端已有的 GET /ai/rag?question=xxx 接口。
 * 2. 不依赖 Vue/React 等前端框架，复制即可运行。
 * 3. 会话列表暂存在浏览器 localStorage，刷新页面后仍可恢复。
 * 4. 右侧工具调用区为可选能力：当前后端未返回 toolCalls 时会显示占位说明；
 *    后续后端如果增加 toolCalls 字段，本页面会自动渲染，无需修改前端。
 */
(function () {
  'use strict';

  /* ---------------------------- 常量与 DOM ---------------------------- */

  // localStorage 的 key，加版本号避免后续结构升级时与旧数据冲突。
  const STORAGE_KEY = 'guilinai-sessions-v1';

  // 接口地址使用相对 URL 生成，兼容直接部署在根路径或 Spring Boot context-path 下。
  const API_URL = new URL('ai/rag', window.location.href).toString();

  // 缓存页面中需要反复操作的 DOM 节点。
  const dom = {
    sessionList: document.getElementById('sessionList'),
    newSessionButton: document.getElementById('newSessionButton'),
    messageList: document.getElementById('messageList'),
    questionInput: document.getElementById('questionInput'),
    sendButton: document.getElementById('sendButton'),
    statusText: document.getElementById('statusText'),
    knowledgeBaseSelect: document.getElementById('knowledgeBaseSelect'),
    sourceList: document.getElementById('sourceList'),
    sourceCount: document.getElementById('sourceCount'),
    toolList: document.getElementById('toolList'),
    toolCount: document.getElementById('toolCount')
  };

  /* ---------------------------- 应用状态 ---------------------------- */

  // state 只保存前端运行期状态：所有会话、当前会话、请求控制器、发送状态。
  const state = {
    sessions: [],
    currentId: null,
    controller: null,
    sending: false
  };

  /* ---------------------------- 工具函数 ---------------------------- */

  /**
   * 生成唯一 ID。
   * 优先使用浏览器原生 crypto.randomUUID，不支持时退化为时间戳 + 随机数。
   */
  function createId() {
    if (window.crypto && typeof window.crypto.randomUUID === 'function') {
      return window.crypto.randomUUID();
    }
    return Date.now().toString(36) + '-' + Math.random().toString(36).slice(2);
  }

  /**
   * 格式化时间，用于会话列表展示。
   */
  function formatTime(value) {
    const date = new Date(value);
    if (Number.isNaN(date.getTime())) return '';
    return date.toLocaleString('zh-CN', {
      month: '2-digit',
      day: '2-digit',
      hour: '2-digit',
      minute: '2-digit'
    });
  }

  /**
   * 从标题或问题中生成简短会话名。
   */
  function makeSessionTitle(text) {
    const clean = String(text || '').replace(/\s+/g, ' ').trim();
    return clean.length > 20 ? clean.slice(0, 20) + '…' : (clean || '新会话');
  }

  /**
   * 创建一条消息对象。
   */
  function createMessage(role, text, sources, toolCalls) {
    return {
      id: createId(),
      role: role,
      text: String(text || ''),
      sources: Array.isArray(sources) ? sources : [],
      toolCalls: Array.isArray(toolCalls) ? toolCalls : [],
      createdAt: Date.now()
    };
  }

  /**
   * 创建一个新会话对象。
   */
  function createSession() {
    return {
      id: createId(),
      title: '新会话',
      createdAt: Date.now(),
      messages: []
    };
  }

  /**
   * 获取当前会话对象。
   */
  function currentSession() {
    return state.sessions.find(function (session) {
      return session.id === state.currentId;
    }) || null;
  }

  /* ---------------------------- 本地存储 ---------------------------- */

  /**
   * 从 localStorage 加载会话。
   * 对异常数据和存储不可用情况做兜底，避免页面白屏。
   */
  function loadSessions() {
    try {
      const raw = window.localStorage.getItem(STORAGE_KEY);
      if (!raw) return [];

      const parsed = JSON.parse(raw);
      if (!Array.isArray(parsed)) return [];

      // 只保留结构合法的数据，防止旧版本或手工修改导致渲染失败。
      return parsed
        .filter(function (session) {
          return session && typeof session.id === 'string' && Array.isArray(session.messages);
        })
        .map(function (session) {
          return {
            id: session.id,
            title: String(session.title || '新会话'),
            createdAt: Number(session.createdAt) || Date.now(),
            messages: session.messages
              .filter(function (message) {
                return message && (message.role === 'user' || message.role === 'assistant');
              })
              .map(function (message) {
                return {
                  id: String(message.id || createId()),
                  role: message.role,
                  text: String(message.text || ''),
                  sources: normalizeSources(message.sources),
                  toolCalls: normalizeToolCalls(message.toolCalls),
                  createdAt: Number(message.createdAt) || Date.now()
                };
              })
          };
        });
    } catch (error) {
      console.warn('读取本地会话失败，已使用空会话：', error);
      return [];
    }
  }

  /**
   * 保存会话到 localStorage。
   * 存储失败时只提示控制台，不影响当前页面继续使用。
   */
  function saveSessions() {
    try {
      window.localStorage.setItem(STORAGE_KEY, JSON.stringify(state.sessions));
    } catch (error) {
      console.warn('保存本地会话失败：', error);
    }
  }

  /* ---------------------------- 响应数据规范化 ---------------------------- */

  /**
   * 规范化 sources 数据。
   * 后端当前返回字段为 citationId/file/page/snippet/cited，这里做类型兜底。
   */
  function normalizeSources(value) {
    if (!Array.isArray(value)) return [];

    return value.map(function (item, index) {
      if (!item || typeof item !== 'object') return null;

      const citationId = Number(item.citationId);
      const page = Number(item.page);

      return {
        citationId: Number.isFinite(citationId) ? citationId : index + 1,
        file: String(item.file || 'unknown'),
        page: Number.isFinite(page) ? page : 0,
        snippet: String(item.snippet || ''),
        cited: Boolean(item.cited)
      };
    }).filter(Boolean);
  }

  /**
   * 规范化 toolCalls 数据。
   * 当前后端暂无该字段；如果后续返回数组，这里会自动展示。
   */
  function normalizeToolCalls(value) {
    if (!Array.isArray(value)) return [];

    return value.map(function (item) {
      if (!item || typeof item !== 'object') return null;

      const args = item.arguments || item.args || {};
      const result = item.result === undefined || item.result === null ? '' : item.result;

      return {
        name: String(item.name || item.tool || '未知工具'),
        arguments: typeof args === 'string' ? args : JSON.stringify(args),
        result: typeof result === 'string' ? result : JSON.stringify(result)
      };
    }).filter(Boolean);
  }

  /* ---------------------------- 页面渲染 ---------------------------- */

  /**
   * 渲染左侧会话列表。
   */
  function renderSessions() {
    dom.sessionList.textContent = '';

    state.sessions.forEach(function (session) {
      const button = document.createElement('button');
      button.type = 'button';
      button.className = 'session-item' + (session.id === state.currentId ? ' active' : '');

      const title = document.createElement('div');
      title.className = 'session-title';
      title.textContent = session.title;

      const time = document.createElement('div');
      time.className = 'session-time';
      time.textContent = formatTime(session.createdAt);

      button.appendChild(title);
      button.appendChild(time);
      button.addEventListener('click', function () {
        if (state.sending) return;
        state.currentId = session.id;
        renderAll();
      });

      dom.sessionList.appendChild(button);
    });
  }

  /**
   * 渲染中间问答区。
   */
  function renderMessages() {
    dom.messageList.textContent = '';

    const session = currentSession();
    if (!session) return;

    session.messages.forEach(function (message) {
      const wrapper = document.createElement('div');
      wrapper.className = 'message ' + message.role;

      const meta = document.createElement('div');
      meta.className = 'message-meta';
      meta.textContent = message.role === 'user' ? '我' : 'Agent';
      wrapper.appendChild(meta);

      const content = document.createElement('div');
      // 使用 textContent 而不是 innerHTML，避免模型输出中的 HTML 造成脚本注入。
      content.textContent = message.text;
      wrapper.appendChild(content);

      // 如果回答中包含 [1][2] 标记，在消息下方显示对应引用编号。
      if (message.role === 'assistant' && message.sources.length > 0) {
        const citationBox = document.createElement('div');
        citationBox.className = 'message-citations';

        message.sources.forEach(function (source) {
          const chip = document.createElement('span');
          chip.className = 'citation-chip';
          chip.textContent = '[' + source.citationId + ']';
          citationBox.appendChild(chip);
        });

        wrapper.appendChild(citationBox);
      }

      dom.messageList.appendChild(wrapper);
    });

    // 每次渲染后滚动到最新消息。
    requestAnimationFrame(function () {
      dom.messageList.scrollTop = dom.messageList.scrollHeight;
    });
  }

  /**
   * 渲染右侧 sources 引用面板。
   * 默认展示当前会话最后一条 assistant 消息的 sources。
   */
  function renderSources() {
    dom.sourceList.textContent = '';

    const session = currentSession();
    const lastAssistant = session
      ? session.messages.slice().reverse().find(function (message) {
          return message.role === 'assistant';
        })
      : null;

    const sources = lastAssistant ? lastAssistant.sources : [];
    dom.sourceCount.textContent = String(sources.length);

    if (sources.length === 0) {
      const empty = document.createElement('div');
      empty.className = 'empty';
      empty.textContent = '回答后，这里会显示引用的文档、页码和原文片段。';
      dom.sourceList.appendChild(empty);
      return;
    }

    sources.forEach(function (source) {
      const card = document.createElement('div');
      card.className = 'source-card';

      const title = document.createElement('div');
      title.className = 'source-title';
      title.textContent = '[' + source.citationId + '] ' + source.file;

      const meta = document.createElement('div');
      meta.className = 'source-meta';
      meta.textContent = (source.page > 0 ? '第 ' + source.page + ' 页' : '页码未知') +
        ' · ' + (source.cited ? '模型明确引用' : '兜底展示');

      const snippet = document.createElement('div');
      snippet.className = 'source-snippet';
      snippet.textContent = source.snippet || '暂无片段';

      card.appendChild(title);
      card.appendChild(meta);
      card.appendChild(snippet);
      dom.sourceList.appendChild(card);
    });
  }

  /**
   * 渲染右侧工具调用面板。
   * 当前后端未返回 toolCalls，因此会显示说明；后续后端补字段后自动展示。
   */
  function renderToolCalls() {
    dom.toolList.textContent = '';

    const session = currentSession();
    const lastAssistant = session
      ? session.messages.slice().reverse().find(function (message) {
          return message.role === 'assistant';
        })
      : null;

    const toolCalls = lastAssistant ? lastAssistant.toolCalls : [];
    dom.toolCount.textContent = String(toolCalls.length);

    if (toolCalls.length === 0) {
      const empty = document.createElement('div');
      empty.className = 'empty';
      empty.textContent = '当前接口未返回工具调用明细。后端增加 toolCalls 字段后，这里会自动展示工具名、参数和结果。';
      dom.toolList.appendChild(empty);
      return;
    }

    toolCalls.forEach(function (toolCall) {
      const card = document.createElement('div');
      card.className = 'tool-card';

      const title = document.createElement('div');
      title.className = 'tool-title';
      title.textContent = toolCall.name;

      const meta = document.createElement('div');
      meta.className = 'tool-meta';
      meta.textContent = '参数：' + (toolCall.arguments || '{}');

      const result = document.createElement('div');
      result.className = 'tool-result';
      result.textContent = toolCall.result || '无返回结果';

      card.appendChild(title);
      card.appendChild(meta);
      card.appendChild(result);
      dom.toolList.appendChild(card);
    });
  }

  /**
   * 统一渲染所有区域。
   */
  function renderAll() {
    renderSessions();
    renderMessages();
    renderSources();
    renderToolCalls();
  }

  /**
   * 设置发送按钮和状态文字。
   */
  function setSending(sending) {
    state.sending = sending;
    dom.sendButton.disabled = sending;
    dom.newSessionButton.disabled = sending;
    dom.statusText.textContent = sending ? '检索并生成中…' : '就绪';
  }

  /* ---------------------------- 网络请求 ---------------------------- */

  /**
   * 调用现有 /ai/rag 接口。
   * 对 HTTP 错误、空响应、字段缺失都做了校验。
   */
  async function askRag(question) {
    state.controller = new AbortController();

    const response = await fetch(API_URL + '?question=' + encodeURIComponent(question), {
      method: 'GET',
      signal: state.controller.signal,
      headers: {
        'Accept': 'application/json'
      }
    });

    if (!response.ok) {
      let detail = '';
      try {
        detail = await response.text();
      } catch (error) {
        detail = '';
      }
      throw new Error('请求失败：HTTP ' + response.status + (detail ? ' ' + detail.slice(0, 200) : ''));
    }

    const data = await response.json();
    if (!data || typeof data.answer !== 'string') {
      throw new Error('后端响应格式不正确：缺少 answer 字段');
    }

    return {
      answer: data.answer,
      sources: normalizeSources(data.sources),
      toolCalls: normalizeToolCalls(data.toolCalls)
    };
  }

  /* ---------------------------- 业务动作 ---------------------------- */

  /**
   * 新建会话并切换过去。
   */
  function startNewSession() {
    if (state.sending) return;

    const session = createSession();
    state.sessions.unshift(session);
    state.currentId = session.id;

    saveSessions();
    renderAll();
    dom.questionInput.focus();
  }

  /**
   * 发送当前输入框中的问题。
   */
  async function sendQuestion() {
    if (state.sending) return;

    const question = dom.questionInput.value.trim();
    if (!question) return;

    // 没有会话时自动创建一个，避免用户必须先点“新会话”。
    if (!currentSession()) {
      const session = createSession();
      state.sessions.unshift(session);
      state.currentId = session.id;
    }

    const session = currentSession();

    // 首条用户消息作为会话标题，方便左侧识别。
    if (session.messages.length === 0) {
      session.title = makeSessionTitle(question);
    }

    // 先追加用户消息，让用户立即看到输入内容。
    session.messages.push(createMessage('user', question));
    dom.questionInput.value = '';
    saveSessions();
    renderAll();

    setSending(true);

    try {
      const result = await askRag(question);

      // 请求成功后再追加 Agent 回答、引用来源和工具调用记录。
      session.messages.push(createMessage('assistant', result.answer, result.sources, result.toolCalls));
      saveSessions();
      renderAll();
    } catch (error) {
      // 请求失败时也在对话区显示错误，便于排查接口或模型配置问题。
      const message = error && error.name === 'AbortError'
        ? '请求已取消。'
        : ('请求失败：' + (error && error.message ? error.message : '未知错误'));

      session.messages.push(createMessage('assistant', message));
      saveSessions();
      renderAll();
    } finally {
      state.controller = null;
      setSending(false);
      dom.questionInput.focus();
    }
  }

  /* ---------------------------- 事件绑定 ---------------------------- */

  /**
   * 绑定按钮、输入框和快捷键事件。
   */
  function bindEvents() {
    dom.sendButton.addEventListener('click', sendQuestion);
    dom.newSessionButton.addEventListener('click', startNewSession);

    // Enter 发送，Shift + Enter 换行。
    dom.questionInput.addEventListener('keydown', function (event) {
      if (event.key === 'Enter' && !event.shiftKey) {
        event.preventDefault();
        sendQuestion();
      }
    });

    // 知识库选择目前只有一个默认值；这里保留事件，后续扩展多知识库时可直接接后端。
    dom.knowledgeBaseSelect.addEventListener('change', function () {
      console.info('当前选择的知识库：', dom.knowledgeBaseSelect.value);
    });
  }

  /* ---------------------------- 启动入口 ---------------------------- */

  /**
   * 页面初始化：加载本地会话，没有会话时自动创建一个。
   */
  function init() {
    state.sessions = loadSessions();

    if (state.sessions.length === 0) {
      state.sessions.push(createSession());
    }

    state.currentId = state.sessions[0].id;

    bindEvents();
    renderAll();
    dom.questionInput.focus();
  }

  init();
})();
