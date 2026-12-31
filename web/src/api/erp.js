import request from '@/utils/request'

/**
 * WebGame ERP 管理面 API。
 *
 * baseURL 由 SOYS 契约注入：生产 = /api/plugins/WebGame，开发 = /dev-api 代理；
 * 路径与后端 Controller 类级前缀 /erp/* 一一对应。
 */

/* ================= 运行概览（只读） ================= */
export function getStatus() {
  return request({ url: '/erp/status/overview', method: 'get' })
}

/* ================= WS 会话（只读） ================= */
export function listSessions() {
  return request({ url: '/erp/session/list', method: 'get' })
}

export function kickSession(sessionId) {
  return request({ url: '/erp/session/kick', method: 'post', params: { sessionId } })
}

/* ================= 插件配置文件（数据驱动） ================= */
export function listConfigFiles() {
  return request({ url: '/erp/config/files', method: 'get' })
}

export function loadConfigFile(file) {
  return request({ url: '/erp/config/load', method: 'get', params: { file } })
}

export function saveConfigFile(file, data) {
  return request({ url: '/erp/config/save', method: 'post', params: { file }, data })
}

/* ================= 客户端版本（Eaglercraft 多版本热加装） ================= */
export function listClients() {
  return request({ url: '/erp/clients/list', method: 'get' })
}

/** Minecraft 版本枚举（版本名 + 协议号）。 */
export function listMcVersions() {
  return request({ url: '/erp/clients/mc-versions', method: 'get' })
}

export function clientImpact(id) {
  return request({ url: '/erp/clients/impact', method: 'get', params: { id } })
}

export function setClientEnabled(id, enabled, kick) {
  return request({ url: '/erp/clients/enabled', method: 'post', params: { id, enabled, kick } })
}

export function deleteClient(id) {
  return request({ url: '/erp/clients/delete', method: 'post', params: { id } })
}

export function reorderClients(ids) {
  return request({ url: '/erp/clients/order', method: 'post', data: { ids } })
}

export function setClientAllowSelect(allow) {
  return request({ url: '/erp/clients/allow-player-select', method: 'post', params: { allow } })
}

export function createClient(payload) {
  return request({ url: '/erp/clients/create', method: 'post', data: payload })
}

export function updateClient(id, payload) {
  return request({ url: '/erp/clients/update', method: 'post', params: { id }, data: payload })
}

// ===== 云游戏客户端 =====

export function listCloudClients(scope) {
  return request({ url: '/erp/cloud-clients/list', method: 'get', params: { scope } })
}

export function listCloudClientScopes() {
  return request({ url: '/erp/cloud-clients/scopes', method: 'get' })
}

export function setCloudClientScope(id, adminScope) {
  return request({ url: '/erp/cloud-clients/scope', method: 'post', params: { id, adminScope } })
}

export function setCloudClientEnabled(id, enabled) {
  return request({ url: '/erp/cloud-clients/enabled', method: 'post', params: { id, enabled } })
}

export function setDefaultCloudClient(id) {
  return request({ url: '/erp/cloud-clients/default', method: 'post', params: { id } })
}

export function deleteCloudClient(id) {
  return request({ url: '/erp/cloud-clients/delete', method: 'post', params: { id } })
}

export function forceEndCloudClientSession(id, reason) {
  return request({ url: '/erp/cloud-clients/session/force-end', method: 'post', params: { id, reason } })
}

export function restartCloudClientGame(id) {
  return request({ url: '/erp/cloud-clients/game/restart', method: 'post', params: { id } })
}

export function reorderCloudClients(ids) {
  return request({ url: '/erp/cloud-clients/order', method: 'post', data: { ids } })
}

export function setCloudClientAllowSelect(allow) {
  return request({ url: '/erp/cloud-clients/allow-player-select', method: 'post', params: { allow } })
}

export function createCloudClient(payload) {
  return request({ url: '/erp/cloud-clients/create', method: 'post', data: payload })
}

// ===== 云游戏客户端运行态（心跳/手动刷新/密钥） =====

export function refreshCloudClient(id) {
  return request({ url: '/erp/cloud-clients/refresh', method: 'post', params: { id } })
}

export function refreshAllCloudClients(scope) {
  return request({ url: '/erp/cloud-clients/refresh-all', method: 'post', params: { scope } })
}

export function updateCloudClientKey(id, key) {
  return request({ url: '/erp/cloud-clients/key', method: 'post', params: { id, key } })
}

export function updateCloudClient(id, payload) {
  return request({ url: '/erp/cloud-clients/update', method: 'post', params: { id }, data: payload })
}

// ===== 云机绑定台账（与上面的设备记录是两个键：地址 vs 设备 ID） =====
// 地址就是绑定关系本身，所以绑定不新开页面：新增设备时填地址即触发绑定。

export function listCloudBindings() {
  return request({ url: '/erp/cloud-bindings/list', method: 'get' })
}

export function requestCloudBinding(address) {
  return request({ url: '/erp/cloud-bindings/request', method: 'post', params: { address } })
}

export function releaseCloudBinding(id) {
  return request({ url: '/erp/cloud-bindings/release', method: 'post', params: { id } })
}

// 云游戏本地制品下发方式配置（是否允许管理员在弹窗里选择推送 / 临时下载链接）
export function getCloudDeployConfig() {
  return request({ url: '/erp/cloud-clients/deploy-config', method: 'get' })
}

// 下发客户端包更新：后台下载/解包，立刻返回
// mode: push（服务端经 8090 推送）/ temp-url（签发临时下载链接由云机拉取）
export function pushCloudClientUpdate(id, packageId, mode) {
  return request({
    url: '/erp/cloud-clients/push-update',
    method: 'post',
    params: { id, packageId, mode: mode || 'push' }
  })
}

// ===== 统一客户端制品库（客户端管理） =====

export function listClientPackages(type) {
  return request({ url: '/erp/client-packages/list', method: 'get', params: { type } })
}

export function updateClientPackage(id, payload) {
  return request({ url: '/erp/client-packages/update', method: 'post', params: { id }, data: payload })
}

export function setClientPackageEnabled(id, enabled) {
  return request({ url: '/erp/client-packages/enabled', method: 'post', params: { id, enabled } })
}

export function deleteClientPackage(id) {
  return request({ url: '/erp/client-packages/delete', method: 'post', params: { id } })
}

export function initClientPackageUpload(payload) {
  return request({ url: '/erp/client-packages/upload/init', method: 'post', data: payload })
}

export function uploadClientPackageChunk(uploadId, index, data) {
  return request({
    url: '/erp/client-packages/upload/chunk',
    method: 'post',
    params: { uploadId },
    data: { index, data }
  })
}

export function finishClientPackageUpload(uploadId) {
  return request({ url: '/erp/client-packages/upload/finish', method: 'post', params: { uploadId } })
}

export function abortClientPackageUpload(uploadId) {
  return request({ url: '/erp/client-packages/upload/abort', method: 'post', params: { uploadId } })
}

export function registerExternalClientPackage(payload) {
  return request({ url: '/erp/client-packages/external', method: 'post', data: payload })
}

// 直链制品：重新探测上游元数据 / 拉发布源 / 主动刷新云机下载进度
export function probeClientPackage(id) {
  return request({ url: '/erp/client-packages/probe', method: 'post', params: { id } })
}

export function refreshClientPackageFeed(id) {
  return request({ url: '/erp/client-packages/feed/refresh', method: 'post', params: { id } })
}

export function refreshCloudClientProgress(id) {
  return request({ url: '/erp/cloud-clients/progress-refresh', method: 'post', params: { id } })
}

/* ================= 云游戏显示参数（全局默认 + 单机覆盖） ================= */

export function listCloudDisplay() {
  return request({ url: '/erp/cloud-display/list', method: 'get' })
}

export function resolveCloudDisplay(clientId) {
  return request({ url: '/erp/cloud-display/resolve', method: 'get', params: { clientId } })
}

export function saveCloudDisplay(clientId, payload) {
  return request({ url: '/erp/cloud-display/save', method: 'post', params: { clientId }, data: payload })
}

export function resetCloudDisplay(clientId) {
  return request({ url: '/erp/cloud-display/reset', method: 'post', params: { clientId } })
}

/* ================= 云游戏运行参数（服务端权威 Java/启动参数） ================= */

export function listCloudRuntime() {
  return request({ url: '/erp/cloud-runtime/list', method: 'get' })
}

export function resolveCloudRuntime(clientId) {
  return request({ url: '/erp/cloud-runtime/resolve', method: 'get', params: { clientId } })
}

export function saveCloudRuntime(clientId, payload, restart) {
  return request({
    url: '/erp/cloud-runtime/save',
    method: 'post',
    params: { clientId, restart: restart ? 'true' : 'false' },
    data: Object.assign({}, payload, { restart: !!restart })
  })
}

export function resetCloudRuntime(clientId) {
  return request({ url: '/erp/cloud-runtime/reset', method: 'post', data: { clientId } })
}

export function getCloudRuntimeJava(clientId) {
  // 后端访问云机 agent 的内部超时为 8s；这里留足余量，避免前端 10s 默认超时先到，
  // 把后端本可返回的具体错误吞成笼统的「系统接口请求超时」。
  return request({ url: '/erp/cloud-runtime/java', method: 'get', params: { clientId }, timeout: 15000 })
}

export function deployCloudRuntimeJava(clientId, packageId, force, mode) {
  return request({
    url: '/erp/cloud-runtime/java/deploy',
    method: 'post',
    data: { clientId, packageId, force: !!force, mode: mode || 'push' },
    timeout: 20000
  })
}

export function getCloudRuntimeJavaStatus(clientId) {
  return request({ url: '/erp/cloud-runtime/java/status', method: 'get', params: { clientId }, timeout: 15000 })
}

/* ================= 云机运行参数（cloud-stream stream-config.toml） ================= */

// 返回体里的 data 是云机原样的 JSON 字符串（24 个键的分级描述），调用方自行 JSON.parse。
export function getCloudMachineConfig(clientId) {
  return request({ url: '/erp/cloud-clients/config', method: 'get', params: { id: clientId } })
}

export function setCloudMachineConfig(clientId, key, value) {
  return request({ url: '/erp/cloud-clients/config/set', method: 'post', params: { id: clientId, key, value } })
}

// #10 云机维护中心：ERP 代理 agent 维护 API（cloud_key 留在服务端，不下发浏览器）
export function getCloudMaintenanceLink(clientId) {
  return request({ url: '/erp/cloud-clients/maintenance/link', method: 'get', params: { id: clientId } })
}

export function cloudMaintenanceProxy(clientId, api, params) {
  return request({
    url: '/erp/cloud-clients/maintenance/proxy',
    method: 'post',
    params: Object.assign({ id: clientId, api }, params || {}),
    timeout: 180000
  })
}

// ===== 云游戏客户端包制品库（旧端点兼容） =====

export function listCloudPackages() {
  return request({ url: '/erp/cloud-packages/list', method: 'get' })
}

export function updateCloudPackage(id, payload) {
  return request({ url: '/erp/cloud-packages/update', method: 'post', params: { id }, data: payload })
}

export function setCloudPackageEnabled(id, enabled) {
  return request({ url: '/erp/cloud-packages/enabled', method: 'post', params: { id, enabled } })
}

export function deleteCloudPackage(id) {
  return request({ url: '/erp/cloud-packages/delete', method: 'post', params: { id } })
}

export function initCloudPackageUpload(payload) {
  return request({ url: '/erp/cloud-packages/upload/init', method: 'post', data: payload })
}

export function uploadCloudPackageChunk(uploadId, index, data) {
  return request({
    url: '/erp/cloud-packages/upload/chunk',
    method: 'post',
    params: { uploadId },
    data: { index, data }
  })
}

export function finishCloudPackageUpload(uploadId) {
  return request({ url: '/erp/cloud-packages/upload/finish', method: 'post', params: { uploadId } })
}

export function abortCloudPackageUpload(uploadId) {
  return request({ url: '/erp/cloud-packages/upload/abort', method: 'post', params: { uploadId } })
}
