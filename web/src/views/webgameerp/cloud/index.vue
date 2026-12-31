<template>
  <div class="app-container">
    <el-row :gutter="10" class="mb8">
      <el-col :span="1.5">
        <el-button type="primary" icon="el-icon-refresh" size="mini" :loading="loading" @click="getList">刷新</el-button>
      </el-col>
      <el-col :span="1.5">
        <el-button type="success" icon="el-icon-plus" size="mini" @click="openCreate">新增客户端</el-button>
      </el-col>
      <el-col :span="1.5">
        <el-button
          type="warning"
          icon="el-icon-refresh-right"
          size="mini"
          :loading="refreshingAll"
          @click="handleRefreshAll"
        >全部刷新</el-button>
      </el-col>
      <el-col :span="1.5">
        <el-button
          type="info"
          icon="el-icon-full-screen"
          size="mini"
          @click="openDisplay(null)"
        >全局显示参数</el-button>
      </el-col>
      <el-col :span="1.5">
        <el-button
          type="warning"
          icon="el-icon-cpu"
          size="mini"
          @click="openRuntime(null)"
        >全局运行参数</el-button>
      </el-col>
      <el-col :span="7">
        <span class="entry-hint">允许玩家自选客户端：</span>
        <el-switch
          v-model="allowPlayerSelect"
          :disabled="allowSelectSaving"
          @change="onAllowSelectChange"
        />
        <span class="entry-hint" style="margin-left: 8px">关闭后 /cloud/ 直接进入默认客户端</span>
      </el-col>
      <el-col :span="9">
        <span class="entry-hint">玩家入口：{{ entryUrl }}</span>
      </el-col>
      <el-col :span="24">
        <span class="entry-hint">
          URL 客户端默认由 MC 端口同端口转播（/cloud/&lt;id&gt;/live/），玩家只需访问 MC 端口，不必为云主机单独做端口映射；
          关掉 cloud.same-port-relay 后回退为直连跳转。
        </span>
      </el-col>
      <el-col :span="24" style="margin-top: 4px">
        <span class="entry-hint">
          绑定 = 填地址：保存设备地址时向云机发起认领，口令由云机生成并回调写入台账（页面永不显示明文）；
          「解约」先通知云机清空归属，送达后才删除台账。
        </span>
      </el-col>
      <el-col :span="24" style="margin-top: 8px">
        <span class="entry-hint">标签：</span>
        <el-select
          v-model="scope"
          size="mini"
          style="width: 180px"
          @change="onScopeChange"
        >
          <el-option label="全部" value="all" />
          <el-option
            v-for="s in scopeOptions"
            :key="s.value"
            :label="s.label + '（' + s.count + '）'"
            :value="s.value"
          />
        </el-select>
        <span class="entry-hint" style="margin-left: 8px">
          标签只用于列表分类，不参与调度，也不代表权限边界；换机请先删除旧记录，等云机重新上报生成新 ID。
        </span>
      </el-col>
    </el-row>

    <el-alert
      type="info"
      :closable="false"
      show-icon
      title="云游戏设备的“期望客户端包”只在「更多操作 → 下发更新」时由管理员在弹窗中显式选择并回写；系统不会替你预选任何包。"
      style="margin-bottom: 12px"
    />

    <el-table ref="table" v-loading="loading" :data="rows" size="small">
      <el-table-column label="排序" align="center" width="60">
        <template slot-scope="scope">
          <i class="el-icon-rank drag-handle" title="拖拽调整顺序" />
        </template>
      </el-table-column>
      <el-table-column label="名称" align="center" prop="name" min-width="150" show-overflow-tooltip />
      <el-table-column label="标签" align="center" width="120">
        <template slot-scope="scope">
          <el-tag v-if="scope.row.adminScope" size="mini" type="success">{{ scope.row.adminScope }}</el-tag>
          <el-tag v-else size="mini" type="info">无</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="运行状态" align="center" width="130">
        <template slot-scope="scope">
          <el-tag size="mini" :type="runtimeTagType(scope.row.status)">{{ runtimeLabel(scope.row.status) }}</el-tag>
          <el-tag v-if="scope.row.busy" size="mini" type="warning" style="margin-left: 4px">占用</el-tag>
          <el-tag v-if="scope.row.endUnconfirmed" size="mini" type="danger" style="margin-left: 4px">结束未确认</el-tag>
          <div class="runtime-hint">
            <span v-if="scope.row.latencyMs">延迟 {{ scope.row.latencyMs }}ms</span>
            <span v-else-if="scope.row.version">v{{ scope.row.version }}</span>
            <span v-else>—</span>
          </div>
        </template>
      </el-table-column>
      <el-table-column label="云机归属" align="center" min-width="180">
        <template slot-scope="scope">
          <template v-if="bindingOf(scope.row)">
            <el-tag size="mini" type="success">已绑定</el-tag>
            <div class="runtime-hint" :title="bindingOf(scope.row).address">
              {{ bindingOf(scope.row).machine || '未上报机器名' }}
            </div>
            <el-button
              type="text"
              size="mini"
              style="color: #f56c6c"
              :loading="bindingBusyId === String(bindingOf(scope.row).id)"
              @click="handleRelease(scope.row)"
            >解约</el-button>
          </template>
          <template v-else>
            <el-tag size="mini" type="info">未绑定</el-tag>
            <div>
              <el-button
                type="text"
                size="mini"
                :disabled="!scope.row.address"
                :loading="bindingBusyId === 'new-' + scope.row.id"
                @click="handleBind(scope.row)"
              >绑定</el-button>
            </div>
          </template>
        </template>
      </el-table-column>
      <el-table-column label="别名（门牌）" align="center" min-width="180">
        <template slot-scope="scope">
          <template v-if="scope.row.aliases && scope.row.aliases.length">
            <a
              v-for="a in scope.row.aliases"
              :key="a"
              class="alias-link"
              :href="rootEntry(a)"
              target="_blank"
            >/{{ a }}</a>
          </template>
          <span v-else style="color: #909399">未配置</span>
        </template>
      </el-table-column>
      <el-table-column label="MC 版本" align="center" min-width="120">
        <template slot-scope="scope">
          <span v-if="scope.row.mcVersion">{{ scope.row.mcVersion }}</span>
          <span v-else style="color: #909399">未填写</span>
        </template>
      </el-table-column>
      <el-table-column label="启用" align="center" width="110">
        <template slot-scope="scope">
          <el-switch
            v-model="scope.row.enabled"
            :disabled="scope.row.missing"
            @change="onToggle(scope.row, $event)"
          />
          <el-tag v-if="scope.row.missing" size="mini" type="danger" style="margin-left: 6px">缺失</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="更新进度" align="center" width="160">
        <template slot-scope="scope">
          <template v-if="scope.row.updatePhase && scope.row.updatePhase !== 'idle'">
            <el-progress
              :percentage="scope.row.updatePercent || 0"
              :status="progressStatus(scope.row.updatePhase)"
              :stroke-width="10"
            />
            <div class="runtime-hint" :title="scope.row.updateUrlHost">{{ phaseLabel(scope.row) }}</div>
          </template>
          <span v-else>—</span>
        </template>
      </el-table-column>
      <el-table-column label="操作" align="center" width="380">
        <template slot-scope="scope">
          <el-button
            type="text"
            size="mini"
            :loading="refreshingId === scope.row.id"
            :disabled="!scope.row.address"
            @click="handleRefresh(scope.row)"
          >刷新</el-button>
          <el-button type="text" size="mini" @click="openEdit(scope.row)">编辑</el-button>
          <el-button
            type="text"
            size="mini"
            style="color: #f56c6c"
            :disabled="scope.row.busy || scope.row.endUnconfirmed"
            @click="handleDelete(scope.row)"
          >删除</el-button>
          <el-popover
            placement="bottom-end"
            width="160"
            trigger="click"
            :append-to-body="true"
            popper-class="cloud-more-popover"
          >
            <div class="more-actions">
              <el-button
                type="text"
                size="mini"
                :disabled="scope.row.source !== 'url' || !scope.row.address || scope.row.busy"
                @click="handleMore('push', scope.row)"
              >下发更新</el-button>
              <el-button
                type="text"
                size="mini"
                :disabled="scope.row.defaultVersion || !scope.row.enabled || scope.row.missing"
                @click="handleMore('default', scope.row)"
              >设为默认设备</el-button>
              <el-button type="text" size="mini" @click="handleMore('key', scope.row)">密钥</el-button>
              <el-button type="text" size="mini" @click="handleMore('display', scope.row)">显示参数</el-button>
              <el-button type="text" size="mini" @click="handleMore('runtime', scope.row)">运行参数</el-button>
              <el-button
                type="text"
                size="mini"
                :disabled="!scope.row.address"
                @click="handleMore('config', scope.row)"
              >机器参数</el-button>
              <el-button
                type="text"
                size="mini"
                :disabled="!scope.row.address"
                @click="handleMore('maintenance', scope.row)"
              >网页维护</el-button>
              <el-button
                type="text"
                size="mini"
                :disabled="!scope.row.busy && !scope.row.endUnconfirmed"
                @click="handleMore('forceEnd', scope.row)"
              >强制结束</el-button>
              <el-button
                type="text"
                size="mini"
                :disabled="scope.row.busy || scope.row.endUnconfirmed || !scope.row.address"
                @click="handleMore('restart', scope.row)"
              >重启游戏</el-button>
              <el-button type="text" size="mini" @click="handleMore('openPage', scope.row)">打开页面</el-button>
              <el-button type="text" size="mini" @click="handleMore('copyEntry', scope.row)">复制入口</el-button>
            </div>
            <el-button slot="reference" type="text" size="mini" style="margin-left: 10px">更多操作<i class="el-icon-arrow-down el-icon--right" /></el-button>
          </el-popover>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog
      :title="editEditing ? '编辑云游戏客户端' : '新增云游戏客户端'"
      :visible.sync="editVisible"
      width="680px"
      :close-on-click-modal="false"
    >
      <el-form ref="editForm" :model="editForm" label-width="110px" size="small">
        <el-form-item label="名称">
          <el-input v-model="editForm.name" maxlength="64" placeholder="展示名称" />
        </el-form-item>
        <el-form-item label="设备地址" required>
          <el-input
            v-model="editForm.address"
            placeholder="https://192.168.59.130:8080"
            spellcheck="false"
          />
          <div class="form-hint">
            写完整地址：协议 + 主机 + 端口，例如 https://192.168.59.130:8080。
            保存时按原样拆成「协议 / 主机 / 端口」三列；端口后面多写的斜杠或路径会被忽略。
            地址能不能连通由你自己核对，插件不校验、也不改写你填的协议和端口。
          </div>
        </el-form-item>
        <el-form-item label="客户端包" required>
          <el-select
            v-model="editForm.packageId"
            filterable
            placeholder="选择启用的云游戏客户端包"
            style="width: 100%"
          >
            <el-option
              v-for="pkg in cloudPackages"
              :key="pkg.id"
              :label="pushPackageLabel(pkg)"
              :value="pkg.id"
              :disabled="!pkg.enabled"
            />
          </el-select>
          <div v-if="cloudPackages.length === 0" class="form-hint">
            没有可用的云游戏包，请先到
            <router-link to="/webgameerp/client-center/packages">客户端管理</router-link>
            上传并启用。
          </div>
          <div v-else class="form-hint">
            绑定后玩家进入时按版本自动比对；首次接入仍需云机上已安装会话代理。未绑定包不会自动更新客户端。
          </div>
          <div v-if="editPackage" class="push-detail" style="margin-top: 8px">
            <div>版本：{{ editPackage.version || '未填写' }}</div>
            <div>解包目录：{{ editPackage.targetDir || editPackage.displayPath || '—' }}</div>
            <div>文件大小：{{ formatSize(editPackage.size) }}</div>
            <div>SHA-256：{{ editPackage.sha256 || '—' }}</div>
          </div>
        </el-form-item>
        <el-form-item label="别名">
          <el-input
            v-model="editForm.aliasesText"
            maxlength="200"
            placeholder="如 测试服务器, test（逗号分隔；ASCII 不区分大小写）"
          />
          <div class="form-hint">
            每个别名就是一个短地址 /cloud/&lt;别名&gt;，玩家不用记 ID；全局唯一，不能与保留字冲突。
          </div>
        </el-form-item>
        <el-form-item label="共享设备组名">
          <el-input v-model="editForm.pool" maxlength="24" placeholder="留空 = 不加入共享设备组" />
          <div class="form-hint">
            同一组名的机器共用一个入口 /cloud/pool/&lt;组名&gt;，玩家点进去自动挑一台空闲的；与「标签」无关。
          </div>
        </el-form-item>
        <el-form-item label="标签">
          <el-input v-model="editForm.adminScope" maxlength="24" placeholder="留空 = 不打标签；仅用于 ERP 列表分类" />
          <div class="form-hint">
            纯分类用：ERP 列表按它过滤/分组，不参与调度，也不是权限边界。
          </div>
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="editForm.enabled" />
        </el-form-item>
      </el-form>
      <div slot="footer">
        <el-button size="small" @click="editVisible = false">取消</el-button>
        <el-button type="primary" size="small" :loading="editSaving" @click="submitEdit">保存</el-button>
      </div>
    </el-dialog>

    <el-dialog
      title="选择下发方式"
      :visible.sync="deployMethodVisible"
      width="600px"
      :close-on-click-modal="false"
    >
      <el-alert
        type="info"
        :closable="false"
        show-icon
        style="margin-bottom: 12px"
        title="本地制品只保存在服务端，不会挂载成长期静态资源；请按云机与游戏服之间的网络可达性选择下发方式。"
      />
      <div class="form-hint" style="margin-bottom: 10px">
        目标：{{ deployMethodTargetLabel || '—' }}
      </div>
      <el-radio-group v-model="deployMethodChoice" style="display: block">
        <div style="margin-bottom: 12px">
          <el-radio label="push">服务端推送（推荐）</el-radio>
          <div class="form-hint" style="margin-left: 24px">
            服务端创建下发任务，经 8090 控制通道把文件流式推送到云机 agent 并校验 SHA-256；
            不依赖云机反向访问游戏服端口，也不受 TLS / public-base 配置影响。
          </div>
        </div>
        <div>
          <el-radio label="temp-url">临时下载链接（云机拉取）</el-radio>
          <div class="form-hint" style="margin-left: 24px">
            服务端签发一次性短时效下载链接（默认 {{ deployTempUrlTtlSeconds }} 秒，支持 Range 断点续传），
            云机 agent 反向访问游戏服下载；任务结束、超时或服务端重启后链接立即失效。
            适合云机与游戏服分属不同服务器、8090 不可达但仍可访问游戏服 HTTP(S) 的场景。
          </div>
        </div>
      </el-radio-group>
      <span slot="footer">
        <el-button size="small" @click="deployMethodVisible = false">取消</el-button>
        <el-button type="primary" size="small" @click="confirmDeployMethod">确认下发</el-button>
      </span>
    </el-dialog>

    <el-dialog
      title="下发客户端更新"
      :visible.sync="pushVisible"
      width="620px"
      :close-on-click-modal="false"
    >
      <el-alert
        type="warning"
        :closable="false"
        show-icon
        title="下发会覆盖目标机器当前客户端目录；机器后台下载、解包期间不能起新会话。请确认版本和解包目录。"
        style="margin-bottom: 12px"
      />
      <el-form label-width="100px" size="small">
        <el-form-item label="目标设备">
          <span>{{ pushTarget.name }}（{{ pushTarget.id }}）</span>
        </el-form-item>
        <el-form-item label="客户端包" required>
          <el-select
            v-model="pushPackageId"
            filterable
            placeholder="选择一个启用的云游戏客户端包"
            style="width: 100%"
          >
            <el-option
              v-for="pkg in cloudPackages"
              :key="pkg.id"
              :label="pushPackageLabel(pkg)"
              :value="pkg.id"
              :disabled="!pkg.enabled"
            />
          </el-select>
          <div v-if="cloudPackages.length === 0" class="form-hint">
            没有可用的云游戏包，请先到「客户端管理」上传。
            <router-link to="/webgameerp/client-center/packages">去客户端管理</router-link>
          </div>
        </el-form-item>
        <el-form-item v-if="pushPackage" label="确认信息">
          <div class="push-detail">
            <div>版本：{{ pushPackage.version || '未填写' }}</div>
            <div>解包目录：{{ pushPackage.targetDir || pushPackage.displayPath || '—' }}</div>
            <div>文件大小：{{ formatSize(pushPackage.size) }}</div>
            <div>SHA-256：{{ pushPackage.sha256 || '—' }}</div>
          </div>
          <el-alert
            v-if="pushPackageTooLarge"
            type="error"
            :closable="false"
            show-icon
            style="margin-top: 8px"
            :title="'这个包 ' + formatSize(pushPackage.size) + ' 超过网关联路的安全水位（200 MB）：实测 726 MB 会被网关整包读进内存后 502（OOM），自动下发基本必失败。'"
            :description="pushLargeHint"
          />
          <el-alert
            v-if="pushTarget.packageId && pushTarget.packageId !== pushPackageId"
            type="warning"
            :closable="false"
            show-icon
            title="该设备当前期望包与本次选择不同，下发成功后会把设备期望包改写为本次选择的包。"
            style="margin-top: 8px"
          />
        </el-form-item>
      </el-form>
      <span slot="footer">
        <el-button size="small" :disabled="pushingId !== ''" @click="pushVisible = false">取消</el-button>
        <el-button type="primary" size="small" :disabled="!pushPackageId" :loading="pushingId !== ''" @click="confirmPush">确认下发</el-button>
      </span>
    </el-dialog>

    <el-dialog
      :title="displayClientId ? ('显示参数 · ' + displayClientName) : '全局显示参数（所有未单独配置的云机）'"
      :visible.sync="displayVisible"
      width="600px"
      :close-on-click-modal="false"
    >
      <el-alert
        type="info"
        :closable="false"
        show-icon
        style="margin-bottom: 12px"
        title="保存后在下一次会话生效：会话开始前由服务端下发，云机在启动游戏前写进 options.txt 与实例描述，跑到一半不会改窗口形态。"
      />
      <el-form ref="displayForm" :model="displayForm" label-width="110px" size="small">
        <el-form-item label="全屏形态">
          <el-radio-group v-model="displayForm.model">
            <el-radio label="exclusive">真全屏（等同 F11）</el-radio>
            <el-radio label="windowed">窗口化（调试用）</el-radio>
          </el-radio-group>
          <div class="form-hint">
            真全屏由 MC 自己按桌面尺寸开窗，任务栏另由下面的开关处理；窗口化会留标题栏与边框。
          </div>
        </el-form-item>
        <el-form-item label="窗口尺寸">
          <el-input-number v-model="displayForm.width" :min="0" :max="7680" :step="1" controls-position="right" style="width: 130px" />
          <span style="margin: 0 6px">×</span>
          <el-input-number v-model="displayForm.height" :min="0" :max="4320" :step="1" controls-position="right" style="width: 130px" />
          <div class="form-hint">
            0 × 0 = 跟随串流分辨率（推荐）。填 1920 × 1080 在 <b>1.12.2</b> 上会越界：
            LWJGL2 把这两个值当客户区，再叠 16px 边框 + 20px 标题栏，总共 1936×1100，
            比 1080p 桌面还大 —— 那正是"上面有标题栏、下面有任务栏"的来由。
          </div>
        </el-form-item>
        <el-form-item label="任务栏">
          <el-radio-group v-model="displayForm.taskbar">
            <el-radio label="always">串流期间一定藏</el-radio>
            <el-radio label="auto">跟随 kiosk</el-radio>
            <el-radio label="never">不动任务栏</el-radio>
          </el-radio-group>
          <div class="form-hint">
            任务栏带 WS_EX_TOPMOST，比全屏游戏更"顶层"；不藏就会在画面底部露一条。
            always 与 kiosk 配置无关，会话启动前由云机调一次控制端点。
          </div>
        </el-form-item>
        <el-form-item label="GUI 缩放">
          <el-input-number v-model="displayForm.guiScale" :min="1" :max="4" :step="1" controls-position="right" style="width: 130px" />
          <div class="form-hint">写入 options.txt 的 guiScale；1 = 界面最小、4 = 最大。</div>
        </el-form-item>
        <el-form-item label="帧率上限">
          <el-input-number v-model="displayForm.maxFps" :min="0" :max="260" :step="10" controls-position="right" style="width: 130px" />
          <div class="form-hint">写入 maxFps；0 = 不改（保留客户端已存的值）。</div>
        </el-form-item>
      </el-form>
      <span slot="footer">
        <el-button
          v-if="displayClientId"
          size="small"
          style="float: left; color: #f56c6c"
          :loading="displaySaving"
          @click="resetDisplay"
        >回落全局默认</el-button>
        <el-button size="small" :disabled="displaySaving" @click="displayVisible = false">取消</el-button>
        <el-button type="primary" size="small" :loading="displaySaving" @click="saveDisplay">保存</el-button>
      </span>
    </el-dialog>

    <el-dialog
      :title="runtimeClientId ? ('运行参数 · ' + runtimeClientName) : '全局运行参数（所有未单独配置的云机）'"
      :visible.sync="runtimeVisible"
      width="780px"
      :close-on-click-modal="false"
      @closed="stopRuntimeJavaTimer"
    >
      <el-alert
        type="info"
        :closable="false"
        show-icon
        style="margin-bottom: 12px"
        title="所有参数由服务端下发，云机不再自行决定 Java 版本或启动参数。保存后下次会话生效；「保存并重启当前会话」会立即重启该云机正在运行的客户端，玩家网页会看到「客户端发生改动，正在重启…」遮罩，重新进服后自动揭开。"
      />

      <el-card v-if="runtimeClientId" shadow="never" style="margin-bottom: 12px">
        <div slot="header" style="display: flex; align-items: center; justify-content: space-between">
          <span><b>云机 Java 运行时</b>（只认 resources\game\minecraft\java\jdk-&lt;主版本&gt;）</span>
          <el-button size="mini" icon="el-icon-refresh" :loading="runtimeJavaLoading" @click="refreshRuntimeJava">检测云机 Java</el-button>
        </div>
        <div v-if="!runtimeJavaInfo" class="form-hint">正在检测云机 Java…</div>
        <template v-else>
          <el-alert
            v-if="!runtimeJavaInfo.online"
            type="warning"
            :closable="false"
            show-icon
            :title="runtimeJavaInfo.message || '云机 agent 不可达，请确认已升级支持 Java 下发的 cloud-session-agent'"
          />
          <template v-else>
            <div style="margin-bottom: 8px; font-size: 12px; color: #606266">
              资源目录：<code>{{ runtimeJavaInfo.resourceDir }}</code>
            </div>
            <div style="margin-bottom: 8px">
              <span style="font-size: 12px; margin-right: 8px">已安装：</span>
              <el-tag
                v-for="m in (runtimeJavaInfo.availableMajors || [])"
                :key="'j' + m"
                size="mini"
                type="success"
                style="margin-right: 6px"
              >Java {{ m }}</el-tag>
              <el-tag v-if="!(runtimeJavaInfo.availableMajors || []).length" size="mini" type="danger">尚未安装任何 JDK</el-tag>
            </div>
            <el-alert
              v-if="!runtimeJavaHasEffectiveMajor"
              type="error"
              :closable="false"
              show-icon
              style="margin-bottom: 8px"
              :title="'当前生效 Java ' + runtimeEffectiveJavaMajorNow + ' 未安装在 resources\\game\\minecraft\\java 下，启动会被拒绝（java_missing）。请先在下方下发对应 Java 运行时。'"
            />
            <div style="display: flex; align-items: center; flex-wrap: wrap; gap: 8px">
              <el-select v-model="runtimeDeployPackageId" placeholder="选择 Java 运行时制品（Java 运行时页上传）" size="mini" style="width: 300px">
                <el-option
                  v-for="p in runtimeJavaPackages"
                  :key="p.id"
                  :label="(p.name || p.version || p.id) + '（Java ' + p.javaMajor + ' · ' + (p.source === 'external' ? '直链' : '上传') + '）'"
                  :value="String(p.id)"
                />
              </el-select>
              <el-checkbox v-model="runtimeDeployForce" size="mini">强制重装</el-checkbox>
              <el-button
                type="warning"
                size="mini"
                :loading="runtimeJavaDeploying"
                :disabled="!runtimeDeployPackageId"
                @click="deployRuntimeJava"
              >下发安装到云机</el-button>
            </div>
            <div v-if="runtimeDeployPackageId && deployAllowSelectMethod" class="form-hint" style="margin-top: 4px">
              点击「下发安装到云机」后可选择服务端推送或临时下载链接。
            </div>
            <div v-if="runtimeJavaProgress && runtimeJavaProgress.state && runtimeJavaProgress.state !== 'idle'" style="margin-top: 10px">
              <el-progress
                :percentage="Number(runtimeJavaProgress.percent) || 0"
                :status="runtimeJavaProgress.state === 'done' ? 'success' : ((runtimeJavaProgress.state === 'error' || runtimeJavaProgress.state === 'failed') ? 'exception' : undefined)"
              />
              <div class="form-hint">
                <span v-if="runtimeJavaProgress.taskId">任务 #{{ runtimeJavaProgress.taskId }} · </span>
                <span v-if="runtimeJavaProgress.mode === 'temp-url'">临时下载链接 · </span>
                Java {{ runtimeJavaProgress.javaMajor }} · 状态 {{ runtimeJavaStateLabel(runtimeJavaProgress.state) }}
                <span v-if="runtimeJavaProgress.agentReceived"> · 云机已收齐</span>
                <span v-if="runtimeJavaProgress.detail && runtimeJavaProgress.state !== 'done' && runtimeJavaProgress.state !== 'failed'"> · {{ runtimeJavaProgress.detail }}</span>
                <span v-if="runtimeJavaProgress.error" style="color: #f56c6c"> · {{ runtimeJavaProgress.error }}</span>
                <span v-else-if="runtimeJavaProgress.state === 'done'"> · 目录 {{ runtimeJavaProgress.targetDir || ('resources\\game\\minecraft\\java\\jdk-' + runtimeJavaProgress.javaMajor) }}</span>
              </div>
            </div>
          </template>
        </template>
      </el-card>

      <el-form :model="runtimeForm" label-width="128px" size="small">
        <el-form-item label="Java 主版本">
          <el-input-number v-model="runtimeForm.javaMajor" :min="0" :max="100" :step="1" controls-position="right" style="width: 150px" />
          <div class="form-hint">
            0 = 按客户端版本自动推荐。当前客户端版本 <b>{{ runtimeClientVersion || '未知' }}</b>，
            推荐 <b>Java {{ runtimeRecommendedJavaMajor }}</b>，本次保存后生效 <b>Java {{ runtimeEffectiveJavaMajorNow }}</b>。
            禁止退用更高版本或系统 JDK。
          </div>
        </el-form-item>
        <el-form-item label="堆内存 (MB)">
          <el-input-number v-model="runtimeForm.heapMb" :min="256" :max="131072" :step="512" controls-position="right" style="width: 150px" />
          <div class="form-hint">写入 -Xmx（-Xms 与 -Xmx 同值）。</div>
        </el-form-item>
        <el-form-item label="JVM 参数">
          <el-input
            v-model="runtimeForm.jvmArgs"
            type="textarea"
            :rows="3"
            :placeholder="['-XX:+UseG1GC', '-XX:+ParallelRefProcEnabled'].join('\n')"
          />
          <div class="form-hint">
            每行一条。1.16–1.19 会自动附带离线社交绕过参数（-Dminecraft.api.*），你在这里写的同名 -D 参数放在后面、会覆盖它。
          </div>
        </el-form-item>
        <el-form-item label="游戏参数">
          <el-input
            v-model="runtimeForm.gameArgs"
            type="textarea"
            :rows="3"
            :placeholder="runtimeRecommendedGameArgs"
          />
          <div class="form-hint">
            每行一条，支持 {target}（host:port）、{host}、{port} 占位符。留空 = 按版本自动进服。
            <el-button type="text" size="mini" style="margin-left: 6px" @click="runtimeForm.gameArgs = runtimeRecommendedGameArgs">填入推荐参数</el-button>
            <div style="margin-top: 2px"><b>{{ runtimeRecommendedGameArgs }}</b></div>
          </div>
        </el-form-item>
        <el-form-item label="options 渲染距离">
          <el-input-number v-model="runtimeForm.optRenderDistance" :min="2" :max="64" :step="1" controls-position="right" style="width: 130px" />
        </el-form-item>
        <el-form-item label="options 开关">
          <div class="runtime-opt-switches">
            <el-checkbox v-model="runtimeForm.optFancyGraphics">精美画质 fancyGraphics</el-checkbox>
            <el-checkbox v-model="runtimeForm.optEnableVsync">垂直同步 enableVsync</el-checkbox>
            <el-checkbox v-model="runtimeForm.optPauseOnLostFocus">失焦暂停 pauseOnLostFocus</el-checkbox>
            <el-checkbox v-model="runtimeForm.optOnboardAccessibility">辅助功能引导 onboardAccessibility</el-checkbox>
          </div>
        </el-form-item>
        <el-form-item label="options 附加项">
          <el-input
            v-model="runtimeForm.optionsExtra"
            type="textarea"
            :rows="2"
            :placeholder="['fov:90', 'gamma:1.0'].join('\n')"
          />
          <div class="form-hint">每行 key:value（fullscreen 与 version 由显示参数/版本流程接管，此处会被忽略）。</div>
        </el-form-item>
        <el-form-item label="守护 / 重启参数">
          <div style="display: flex; align-items: center; flex-wrap: wrap; gap: 12px; font-size: 12px">
            <span>停服超时(秒) <el-input-number v-model="runtimeForm.stopTimeoutSec" :min="1" :max="120" size="mini" style="width: 90px" /></span>
            <span>重拉次数 <el-input-number v-model="runtimeForm.restartMax" :min="0" :max="10" size="mini" style="width: 80px" /></span>
            <span>重拉间隔(秒) <el-input-number v-model="runtimeForm.restartBackoffSec" :min="1" :max="120" size="mini" style="width: 90px" /></span>
          </div>
        </el-form-item>
        <el-form-item label="高级覆盖">
          <div style="display: flex; gap: 8px; margin-bottom: 6px">
            <el-input v-model="runtimeForm.mainClass" placeholder="mainClass（留空用实例默认）" size="mini" />
            <el-input v-model="runtimeForm.tweakClass" placeholder="tweakClass（留空不覆盖）" size="mini" />
          </div>
          <div class="form-hint">一般无需填写；仅特殊加载器排障时使用。</div>
        </el-form-item>
      </el-form>
      <span slot="footer">
        <el-button
          v-if="runtimeClientId"
          size="small"
          style="float: left; color: #f56c6c"
          :loading="runtimeSaving"
          @click="resetRuntime"
        >回落全局默认</el-button>
        <el-button size="small" :disabled="runtimeSaving" @click="runtimeVisible = false">取消</el-button>
        <el-button type="primary" size="small" :loading="runtimeSaving" @click="saveRuntime(false)">保存</el-button>
        <el-button
          v-if="runtimeClientId"
          type="warning"
          size="small"
          :loading="runtimeSaving"
          @click="confirmSaveRuntimeRestart"
        >保存并重启当前会话</el-button>
      </span>
    </el-dialog>

    <el-dialog
      :title="'机器参数 · ' + machineConfigClientName"
      :visible.sync="machineConfigVisible"
      width="900px"
      :close-on-click-modal="false"
    >
      <el-alert
        type="info"
        :closable="false"
        show-icon
        style="margin-bottom: 12px"
        title="这里读写的是云机上的 stream-config.toml。可写项保存后需重启云机服务（或下次启动）才生效；「布局」类（dist / 证书 / 游戏根）与「派生」类（mc_report_url）由云机判定不可写，原因写在每行说明里。"
      />
      <div class="mc-bar">
        <span class="mc-source">配置文件：{{ machineConfigSource || '（云机未上报）' }}</span>
        <el-tag v-if="machineConfigRestart" type="warning" size="mini">有参数待重启生效</el-tag>
        <el-button size="mini" style="float: right" :loading="machineConfigLoading" @click="loadMachineConfig">重新读取</el-button>
      </div>
      <el-table
        v-loading="machineConfigLoading"
        :data="machineConfigRows"
        size="mini"
        border
        max-height="470"
        style="margin-top: 8px"
      >
        <el-table-column label="参数" width="160">
          <template slot-scope="scope">
            <span class="mc-mono">{{ scope.row.name }}</span>
            <el-tag v-if="scope.row.tier === 'bootstrap'" type="info" size="mini" style="margin-left: 4px">布局</el-tag>
            <el-tag v-else-if="scope.row.tier === 'derived'" type="info" size="mini" style="margin-left: 4px">派生</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="当前生效值" width="150">
          <template slot-scope="scope">
            <span class="mc-mono">{{ scope.row.shown }}</span>
          </template>
        </el-table-column>
        <el-table-column label="来源" width="72">
          <template slot-scope="scope">
            <el-tag :type="scope.row.source === 'file' ? 'success' : 'info'" size="mini">
              {{ scope.row.source === 'file' ? '文件' : '默认' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="新值" width="190">
          <template slot-scope="scope">
            <el-input
              v-if="scope.row.editable"
              v-model="scope.row.edit"
              size="mini"
              :placeholder="scope.row.shown"
            />
            <span v-else class="form-hint">不可写</span>
          </template>
        </el-table-column>
        <el-table-column label="说明" min-width="230">
          <template slot-scope="scope">
            <div class="mc-brief">{{ scope.row.brief }}</div>
            <div v-if="scope.row.reason" class="form-hint">{{ scope.row.reason }}</div>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="70" align="center">
          <template slot-scope="scope">
            <el-button
              v-if="scope.row.editable"
              type="text"
              size="mini"
              :disabled="scope.row.edit === scope.row.origin"
              :loading="machineConfigSavingKey === scope.row.name"
              @click="saveMachineKey(scope.row)"
            >保存</el-button>
          </template>
        </el-table-column>
      </el-table>
      <span slot="footer">
        <el-button size="small" @click="machineConfigVisible = false">关闭</el-button>
      </span>
    </el-dialog>

    <el-dialog
      :title="'网页维护 · ' + maintClientName"
      :visible.sync="maintVisible"
      width="980px"
      :close-on-click-modal="false"
      @closed="closeMaintenance"
    >
      <div class="mc-bar">
        <span class="mc-source">云机 agent：{{ maintBase || '—' }}</span>
        <el-button size="mini" type="primary" plain :loading="maintLinkLoading" @click="openMaintenancePage">在新标签打开维护页</el-button>
        <el-button size="mini" style="float: right" :loading="maintLoading" @click="refreshMaintenance">刷新</el-button>
      </div>
      <el-tabs v-model="maintTab" @tab-click="onMaintTabClick">
        <el-tab-pane label="概览与服务" name="overview">
          <div class="maint-actions">
            <el-button size="mini" type="success" :disabled="maintBusy" @click="maintService('start')">启动服务</el-button>
            <el-button size="mini" type="warning" :disabled="maintBusy" @click="maintService('restart')">重启服务</el-button>
            <el-button size="mini" type="danger" :disabled="maintBusy" @click="maintService('stop')">停止服务</el-button>
            <el-button size="mini" :disabled="maintBusy" @click="maintUnbind">解绑</el-button>
            <el-button size="mini" type="danger" plain :disabled="maintBusy" @click="maintClearEnv">清理运行环境</el-button>
          </div>
          <pre class="maint-pre">{{ maintPretty(maintOverview) }}</pre>
          <pre v-if="maintActionOut" class="maint-pre">{{ maintActionOut }}</pre>
        </el-tab-pane>
        <el-tab-pane label="配置" name="config">
          <div class="maint-actions">
            <el-button size="mini" :loading="maintLoading" @click="loadMaintConfig">重新读取</el-button>
          </div>
          <el-table :data="maintConfigRows" size="mini" border max-height="380">
            <el-table-column prop="name" label="参数" width="200" />
            <el-table-column label="当前值" min-width="200">
              <template slot-scope="scope"><span class="mc-mono">{{ scope.row.value }}</span></template>
            </el-table-column>
            <el-table-column label="新值" width="220">
              <template slot-scope="scope">
                <el-input v-model="scope.row.edit" size="mini" :placeholder="scope.row.value" />
              </template>
            </el-table-column>
            <el-table-column label="操作" width="70" align="center">
              <template slot-scope="scope">
                <el-button
                  type="text"
                  size="mini"
                  :disabled="maintBusy || scope.row.edit === scope.row.value"
                  @click="saveMaintConfig(scope.row)"
                >保存</el-button>
              </template>
            </el-table-column>
          </el-table>
          <pre v-if="maintActionOut" class="maint-pre">{{ maintActionOut }}</pre>
        </el-tab-pane>
        <el-tab-pane label="日志" name="logs">
          <div class="maint-actions">
            <el-select v-model="maintLogName" size="mini" style="width: 220px" placeholder="日志文件">
              <el-option v-for="f in maintLogFiles" :key="f" :label="f" :value="f" />
            </el-select>
            <el-input v-model.number="maintLogLines" size="mini" style="width: 100px" placeholder="行数" />
            <el-button size="mini" :loading="maintLoading" @click="loadMaintLogs">读取日志</el-button>
            <el-button size="mini" :disabled="!maintLogText" @click="downloadMaintText(maintLogName || 'agent.log', maintLogText)">下载</el-button>
          </div>
          <pre class="maint-pre">{{ maintLogText || '（暂无日志）' }}</pre>
        </el-tab-pane>
        <el-tab-pane label="诊断与更新" name="ops">
          <div class="maint-actions">
            <el-button size="mini" :disabled="maintBusy" @click="maintDiagnose">运行诊断</el-button>
            <el-button size="mini" :disabled="maintBusy" @click="maintUpdateCheck">检查更新</el-button>
            <el-button size="mini" type="warning" :disabled="maintBusy" @click="maintUpdateApply">应用更新</el-button>
          </div>
          <pre class="maint-pre">{{ maintOpsOut || '（尚未执行）' }}</pre>
        </el-tab-pane>
        <el-tab-pane label="审计" name="audit">
          <div class="maint-actions">
            <el-button size="mini" :loading="maintLoading" @click="loadMaintAudit">读取审计</el-button>
          </div>
          <pre class="maint-pre">{{ maintAuditText || '（暂无审计记录）' }}</pre>
        </el-tab-pane>
      </el-tabs>
      <span slot="footer">
        <el-button size="small" @click="maintVisible = false">关闭</el-button>
      </span>
    </el-dialog>
  </div>
</template>

<script>
import {
  listCloudClients,
  listCloudClientScopes,
  setCloudClientEnabled,
  setDefaultCloudClient,
  deleteCloudClient,
  forceEndCloudClientSession,
  restartCloudClientGame,
  reorderCloudClients,
  setCloudClientAllowSelect,
  createCloudClient,
  updateCloudClient,
  refreshCloudClient,
  refreshAllCloudClients,
  updateCloudClientKey,
  pushCloudClientUpdate,
  getCloudDeployConfig,
  listClientPackages,
  listCloudBindings,
  requestCloudBinding,
  releaseCloudBinding,
  refreshCloudClientProgress,
  listCloudDisplay,
  resolveCloudDisplay,
  saveCloudDisplay,
  resetCloudDisplay,
  resolveCloudRuntime,
  saveCloudRuntime,
  resetCloudRuntime,
  getCloudRuntimeJava,
  deployCloudRuntimeJava,
  getCloudRuntimeJavaStatus,
  getCloudMachineConfig,
  setCloudMachineConfig,
  getCloudMaintenanceLink,
  cloudMaintenanceProxy
} from '@/api/erp'
import Sortable from 'sortablejs'

/**
 * 设备地址：管理员一次填完整串（协议 + 主机 + 端口），这里只负责拆出后端要的三列。
 *
 * 端口后面多写的斜杠 / 路径 / 查询串一律**接受并丢弃**：能不能连通是云机那边的事，
 * 由管理员自己核对，插件不替他把关，也不改写他写的协议与端口。
 * 只有真正拆不出来的格式才报错：缺协议、缺端口、端口越界。
 */
const parseAddress = (raw) => {
  const text = (raw || '').trim()
  if (!text) {
    return { error: '请填写设备地址，例如 https://192.168.59.130:8080' }
  }
  const m = /^(https?):\/\/(\[[0-9a-fA-F:.]+\]|[^/:?#\s]+):(\d{1,5})(?:[/?#].*)?$/i.exec(text)
  if (!m) {
    return {
      error: '地址要写成「协议://主机:端口」，例如 https://192.168.59.130:8080'
    }
  }
  const tls = m[1].toLowerCase() === 'https'
  const host = m[2]
  const port = parseInt(m[3], 10)
  if (port < 1 || port > 65535) {
    return { error: '端口要在 1-65535 之间' }
  }
  return { ip: host, port, tls }
}

/** 反向拼回：编辑时把三列还原成管理员当初填的那一条地址。 */
const formatAddress = (ip, port, tls) => {
  if (!ip) return ''
  const host = ip.includes(':') && !ip.startsWith('[') ? `[${ip}]` : ip
  return `${tls ? 'https' : 'http'}://${host}:${port}`
}

const emptyEditForm = () => ({
  id: '',
  name: '',
  address: '',
  packageId: '',
  enabled: true,
  aliasesText: '',
  pool: '',
  adminScope: ''
})

/** 显示参数表单：与服务端 cloud-display.yml 的字段一一对应。 */
const emptyDisplayForm = () => ({
  model: 'exclusive',
  width: 0,
  height: 0,
  taskbar: 'always',
  guiScale: 2,
  maxFps: 120
})

/** 运行参数表单：与后端 CloudRuntimeProfile 字段一一对应（camelCase）。 */
const emptyRuntimeForm = () => ({
  javaMajor: 0,
  heapMb: 2048,
  jvmArgs: '',
  gameArgs: '',
  optRenderDistance: 8,
  optFancyGraphics: true,
  optEnableVsync: false,
  optPauseOnLostFocus: false,
  optOnboardAccessibility: false,
  optionsExtra: '',
  stopTimeoutSec: 15,
  restartMax: 0,
  restartBackoffSec: 5,
  verifyClasses: true,
  extractNatives: true,
  mainClass: '',
  tweakClass: ''
})

export default {
  name: 'WebGameCloudClients',
  data() {
    return {
      loading: false,
      rows: [],
      defaultId: '',
      allowPlayerSelect: true,
      allowSelectSaving: false,
      refreshingAll: false,
      refreshingId: '',
      pushingId: '',
      scope: 'all',
      scopes: [],
      sortable: null,
      editVisible: false,
      editEditing: false,
      editSaving: false,
      editForm: emptyEditForm(),
      cloudPackages: [],
      pushVisible: false,
      pushTarget: {},
      pushPackageId: '',
      /** 下发方式配置：默认关闭 = 固定方案 A（服务端推送），开启后下发前弹窗选择。 */
      deployAllowSelectMethod: false,
      deployTempUrlTtlSeconds: 900,
      deployMethodVisible: false,
      deployMethodAction: '',
      deployMethodChoice: 'push',
      deployMethodTargetLabel: '',
      /** 绑定台账：按地址与设备记录对齐，不按设备 ID（地址才是绑定的键）。 */
      bindings: [],
      bindingBusyId: '',
      /** 显示参数（全局默认 + 单机覆盖）；displayClientId 为空表示正在编辑全局。 */
      displayVisible: false,
      displaySaving: false,
      displayClientId: '',
      displayClientName: '',
      displayForm: emptyDisplayForm(),
      /** 运行参数（服务端权威 Java / 启动参数）；runtimeClientId 为空表示编辑全局默认。 */
      runtimeVisible: false,
      runtimeSaving: false,
      runtimeClientId: '',
      runtimeClientName: '',
      runtimeForm: emptyRuntimeForm(),
      runtimeClientVersion: '',
      runtimeRecommendedJavaMajor: 8,
      runtimeRecommendedGameArgs: '',
      runtimeHasOverride: false,
      runtimeJavaInfo: null,
      runtimeJavaLoading: false,
      runtimeDeployPackageId: '',
      runtimeDeployForce: false,
      runtimeJavaDeploying: false,
      runtimeJavaProgress: null,
      runtimeJavaTimer: null,
      runtimeJavaWasRunning: false,
      runtimeJavaPollFails: 0,
      javaPackages: [],
      /** 云机运行参数（stream-config.toml）：读的是云机生效视图，写只写单键。 */
      machineConfigVisible: false,
      machineConfigLoading: false,
      machineConfigSavingKey: '',
      machineConfigClientId: '',
      machineConfigClientName: '',
      machineConfigSource: '',
      machineConfigRestart: false,
      machineConfigRows: [],
      /** #10 云机网页维护中心（ERP 代理 agent 8090 维护 API） */
      maintVisible: false,
      maintLoading: false,
      maintLinkLoading: false,
      maintBusy: false,
      maintClientId: '',
      maintClientName: '',
      maintBase: '',
      maintTab: 'overview',
      maintOverview: null,
      maintConfigRows: [],
      maintLogName: 'agent.log',
      maintLogLines: 200,
      maintLogFiles: [],
      maintLogText: '',
      maintOpsOut: '',
      maintAuditText: '',
      maintActionOut: '',
      /** 绑定/下发后的短轮询定时器（见 startBindPoll / startUpdatePoll）。 */
      bindPollTimer: null,
      updatePollTimer: null
    }
  },
  computed: {
    entryUrl() {
      return window.location.origin + '/web/plugins/WebGame/cloud/'
    },
    runtimeEffectiveJavaMajorNow() {
      const v = Number(this.runtimeForm.javaMajor) || 0
      return v > 0 ? v : (Number(this.runtimeRecommendedJavaMajor) || 8)
    },
    runtimeJavaHasEffectiveMajor() {
      if (!this.runtimeJavaInfo || !this.runtimeJavaInfo.online) return true
      const avail = this.runtimeJavaInfo.availableMajors || []
      return avail.map(Number).indexOf(Number(this.runtimeEffectiveJavaMajorNow)) !== -1
    },
    runtimeJavaPackages() {
      return (this.javaPackages || []).filter(p => p && (p.type === 'java' || Number(p.javaMajor) > 0))
    },
    scopeOptions() {
      const list = this.scopes.slice()
      const cur = this.scope
      if (cur && cur !== 'all' && !list.some(s => s.value === cur)) {
        list.unshift({
          value: cur,
          label: cur === '__unassigned__' ? '未分配' : cur,
          count: 0
        })
      }
      return list
    },
    pushPackage() {
      return this.cloudPackages.find(p => p.id === this.pushPackageId) || null
    },
    /**
     * 这个包是不是"网关联路搬不动的大包"。
     *
     * 阈值取 200 MiB 是实测出来的水位，不是拍脑袋：209 MB 的 1.12.2 包经
     * HTTP-over-MC 网关 14 秒下完且 sha 对得上；726 MB 的 1.20.1 包会把网关
     * 整包读进堆，直接 OutOfMemoryError → 502。超过这个水位就不建议走自动下发，
     * 让管理员自己拷进云机（路径见 pushPackageTargetPath）。
     */
    pushPackageTooLarge() {
      const p = this.pushPackage
      return !!p && Number(p.size || 0) > 200 * 1024 * 1024
    },
    /**
     * 管理员要手动投放时的精确落地目录：`<云机 resources\game\minecraft\clients>\<包的 target_dir>`。
     *
     * 前半段（clientRoot）只信云机自己在 health.paths.clients 里报的值 —— 云机的
     * game_root 可能是别的盘、或相对 exe，服务端拼不出来。云机没报就返回空串，
     * 页面此时只说"自行投放"，绝不编一个路径（错路径比没路径更坏）。
     */
    pushPackageTargetPath() {
      const p = this.pushPackage
      if (!p) return ''
      const dir = (p.targetDir || '').trim()
      const root = ((this.pushTarget && this.pushTarget.clientRoot) || '').trim()
      if (!dir || !root) return ''
      const sep = root.endsWith('\\') || root.endsWith('/') ? '' : '\\'
      return root + sep + dir
    },
    editPackage() {
      return this.cloudPackages.find(p => p.id === this.editForm.packageId) || null
    },
    /** 大包时给管理员的具体动作（含云机上报的精确落地目录）。 */
    pushLargeHint() {
      const p = this.pushPackage
      if (!p) return ''
      const to = this.pushPackageTargetPath
      const dir = (p.targetDir || '').trim()
      const where = to
        ? '云机上的 ' + to
        : '云机的客户端目录（' + (dir ? 'resources\\game\\minecraft\\clients\\' + dir : 'resources\\game\\minecraft\\clients\\<解包目录>') +
          '；点一次「刷新」让云机报出绝对路径，这里就会显示完整位置）'
      return '建议自行投放：把解压后的客户端目录整体复制到 ' + where +
        '，然后点「刷新」，云机会自检并显示已匹配。'
    }
  },  created() {
    const q = this.$route && this.$route.query ? this.$route.query.scope : ''
    this.scope = typeof q === 'string' && q ? q : 'all'
    this.getList()
    this.loadPackages()
    this.loadDeployConfig()
  },
  beforeDestroy() {
    this.destroySortable()
    this.stopBindPoll()
    this.stopUpdatePoll()
    this.stopRuntimeJavaTimer()
  },
  methods: {
    /**
     * 刷新设备列表。
     *
     * @param {{quiet?: boolean}} [opts] quiet=true 是后台轮询用的：不亮表格 loading 遮罩，
     *        也不顺带重取标签/台账（轮询方自己决定要不要取），避免页面每 2 秒闪一次。
     * @returns {Promise} 列表请求的 promise（轮询方靠它知道这一轮什么时候结束）。
     */
    getList(opts) {
      const quiet = !!(opts && opts.quiet)
      if (!quiet) {
        this.loading = true
        this.loadScopes()
        this.loadBindings()
      }
      return listCloudClients(this.scope).then(res => {
        const data = res.data || {}
        this.destroySortable()
        this.rows = data.rows || []
        this.defaultId = data.defaultId || ''
        this.allowPlayerSelect = data.allowPlayerSelect !== false
        this.$nextTick(this.initSortable)
      }).finally(() => {
        if (!quiet) this.loading = false
      })
    },
    /**
     * 绑定台账。
     *
     * 与设备列表分开取、失败也不影响列表：台账读不到时页面应该显示"未绑定"
     * 而不是整页空白 —— 台账文件刚升级上来时确实可能还不存在。
     */
    loadBindings() {
      return listCloudBindings().then(res => {
        const data = res.data || {}
        this.bindings = data.rows || []
      }).catch(() => {
        this.bindings = []
      })
    },
    /**
     * 绑定完成是异步的：点击/保存只是把认领请求送到云机，口令由云机回调回来才写台账，
     * 实测快则 <1s、慢则 5~10s。以前这里只 setTimeout(loadBindings, 1500) 一次 ——
     * 回调晚一步，页面就一直停在「未绑定」，只能手动刷新。改为短轮询：每 1.5s 查一次
     * 台账和设备行，任意一处出现该端点即停并刷新，最多等 20 秒。
     */
    startBindPoll(address) {
      this.stopBindPoll()
      const ep = this.endpointOf(address)
      if (!ep) return
      const isBound = () =>
        this.bindings.some(b => this.endpointOf(b.address) === ep) ||
        this.rows.some(r => this.endpointOf(r.address) === ep &&
          r.binding && r.binding.id !== undefined && r.binding.id !== null)
      let left = 14
      const tick = () => {
        this.bindPollTimer = null
        const again = () => {
          left -= 1
          if (left > 0) {
            this.bindPollTimer = setTimeout(tick, 1500)
          }
        }
        Promise.all([this.loadBindings(), this.getList({ quiet: true })]).then(() => {
          if (isBound()) {
            this.stopBindPoll()
            this.$message.success('云机已确认绑定')
            return
          }
          again()
        }).catch(again)
      }
      this.bindPollTimer = setTimeout(tick, 800)
    },
    stopBindPoll() {
      if (this.bindPollTimer) {
        clearTimeout(this.bindPollTimer)
        this.bindPollTimer = null
      }
    },
    /**
     * 下发进度轮询。
     *
     * 云机每 N 秒把进度推回服务端一次（N = cloud.update.progress-interval-seconds，默认 5），
     * 列表里的 updatePhase/updateBytes/updatePercent 就是这份快照。以前 confirmPush 之后
     * 只 setTimeout(getList, 3000) 一次：3 秒时多半还停在「云机已受理」，之后不会再自己变，
     * 只能点「刷新进度」。这里改为每 2 秒安静刷一次列表，直到没有任何一行动在进行中
     * （done / failed / idle 均为终态）或超过 30 分钟兜底。
     */
    startUpdatePoll() {
      this.stopUpdatePoll()
      const inflight = ['queued', 'uploading', 'verifying', 'installing', 'accepted', 'downloading', 'extracting', 'swapping']
      let left = 900
      const tick = () => {
        this.updatePollTimer = null
        const again = () => {
          left -= 1
          if (left > 0) {
            this.updatePollTimer = setTimeout(tick, 2000)
          }
        }
        this.getList({ quiet: true }).then(() => {
          const busy = this.rows.some(r => inflight.indexOf(r.updatePhase) >= 0)
          if (busy) again()
        }).catch(again)
      }
      this.updatePollTimer = setTimeout(tick, 1500)
    },
    stopUpdatePoll() {
      if (this.updatePollTimer) {
        clearTimeout(this.updatePollTimer)
        this.updatePollTimer = null
      }
    },
    /**
     * 与后端 `CloudBindingServiceImpl.normalizeAddress` 同口径：
     * 小写 scheme、去尾斜杠、补 80/443。两边不一致的后果是"看起来已绑定、
     * 实际查不到" —— 所以这里刻意重复一遍，而不是在页面上做模糊匹配。
     */
    normalizeAddress(raw) {
      let v = (raw || '').trim()
      while (v.endsWith('/')) v = v.slice(0, -1)
      const sep = v.indexOf('://')
      if (sep <= 0) return ''
      const scheme = v.slice(0, sep).toLowerCase()
      if (scheme !== 'http' && scheme !== 'https') return ''
      let rest = v.slice(sep + 3)
      if (!rest || /\s/.test(rest)) return ''
      const cut = rest.indexOf('/')
      if (cut >= 0) rest = rest.slice(0, cut)
      if (!rest) return ''
      const hasPort = /:\d+$/.test(rest)
      if (!hasPort) rest += scheme === 'https' ? ':443' : ':80'
      return `${scheme}://${rest}`
    },
    /**
     * 设备记录里的 `address` 是后端 `CloudClient.address()` 拼的 **裸 host:port**
     * （scheme 由 `tls` 标志决定），而台账里的地址一定是带 scheme 的完整 URL。
     * 两边直接比会永远不相等，所以这里先按设备自己的 tls 标志补齐 scheme 再归一化。
     */
    addressOf(row) {
      const raw = (row && row.address) || ''
      if (!raw) return ''
      if (raw.indexOf('://') > 0) return this.normalizeAddress(raw)
      const scheme = row && row.tls === true ? 'https' : 'http'
      return this.normalizeAddress(scheme + '://' + raw)
    },
    /**
     * 绑定的键是"主机:端口"，不是 scheme。
     * 云机回调时一律用 http://（cloud-stream 的 binding.rs 只收 http，口令要沿这条通道回写），
     * 而设备记录可能是 tls=true（对外是 https）。按 scheme 严比的话，tls 设备会永远显示"未绑定"，
     * 但云机侧其实早就 Bound 了 —— 这就是之前"台账里有记录、页面却显示未绑定"的根因。
     * 入参同时兼容裸 host:port（设备记录）与完整 URL（台账记录）。
     */
    endpointOf(raw) {
      const v = (raw || '').trim()
      if (!v) return ''
      const sep = v.indexOf('://')
      const authority = sep > 0 ? v.slice(sep + 3) : v
      const hostPort = authority.split('/')[0].replace(/^\//, '')
      if (!hostPort) return ''
      // 统一补默认端口：台账里 http://host 与设备 host:80 是同一个端点。
      return /:\d+$/.test(hostPort) ? hostPort.toLowerCase() : hostPort.toLowerCase() + ':80'
    },
    /**
     * 绑定归属：后端已经在设备行里 join 好（`row.binding`），前端不再自己拼地址比。
     * 拿不到时退回本地台账匹配，保证服务端尚未升级时页面不自相矛盾。
     */
    bindingOf(row) {
      const bound = row && row.binding
      if (bound && bound.id !== undefined && bound.id !== null) {
        return bound
      }
      const ep = this.endpointOf(row && row.address)
      if (!ep) return null
      return this.bindings.find(b => this.endpointOf(b.address) === ep) || null
    },
    /** 新增/编辑弹窗里的地址：与设备记录同一条拼法。 */
    formAddress(form) {
      if (!form || !form.ip || !form.port) return ''
      return this.normalizeAddress(
        `${form.tls === true ? 'https' : 'http'}://${form.ip}:${form.port}`
      )
    },
    handleBind(row) {
      const address = this.addressOf(row)
      if (!address) {
        this.$message.error('该条目没有可用地址（ip:port），先在「编辑」里补上')
        return
      }
      this.bindingBusyId = 'new-' + row.id
      requestCloudBinding(address).then(res => {
        this.$modal.msgSuccess(res.msg || '已发起绑定')
        this.startBindPoll(address)
      }).catch(err => {
        this.$message.warning(
          '绑定未完成：' + ((err && (err.msg || err.message)) || '云机未响应')
        )
      }).finally(() => {
        this.bindingBusyId = ''
      })
    },
    handleRelease(row) {
      const binding = this.bindingOf(row)
      if (!binding) return
      this.$confirm(
        `解约会通知 ${binding.address} 清空归属，送达后才删除台账；` +
          '之后这台云机回到“未绑定”，任何服务器都能再次认领。是否继续？',
        '解约确认',
        { type: 'warning', confirmButtonText: '解约', cancelButtonText: '取消' }
      ).then(() => {
        this.bindingBusyId = String(binding.id)
        releaseCloudBinding(binding.id).then(res => {
          this.$modal.msgSuccess(res.msg || '已解约')
          this.loadBindings()
        }).catch(err => {
          this.$message.warning(
            '解约未完成：' + ((err && (err.msg || err.message)) || '通知未送达')
          )
        }).finally(() => {
          this.bindingBusyId = ''
        })
      }).catch(() => {})
    },
    loadScopes() {
      listCloudClientScopes().then(res => {
        this.scopes = (res.data && res.data.scopes) || []
      }).catch(() => {})
    },
    loadPackages() {
      listClientPackages('cloud').then(res => {
        const data = res.data || {}
        this.cloudPackages = data.rows || data.packages || []
      }).catch(() => {})
    },
    formatSize(n) {
      if (!n) return '0 B'
      if (n >= 1024 * 1024 * 1024) return (n / 1024 / 1024 / 1024).toFixed(2) + ' GB'
      if (n >= 1024 * 1024) return (n / 1024 / 1024).toFixed(1) + ' MB'
      if (n >= 1024) return (n / 1024).toFixed(1) + ' KB'
      return n + ' B'
    },
    pushPackageLabel(pkg) {
      const version = pkg.version ? ` · ${pkg.version}` : ''
      return `${pkg.name}${version}${pkg.enabled ? '' : '（已停用）'}`
    },
    onScopeChange(val) {
      const query = Object.assign({}, this.$route.query)
      if (val && val !== 'all') {
        query.scope = val
      } else {
        delete query.scope
      }
      this.$router.replace({ path: this.$route.path, query })
      this.getList()
    },
    initSortable() {
      this.destroySortable()
      const table = this.$refs.table
      const tbody = table && table.$el.querySelector('.el-table__body-wrapper tbody')
      if (!tbody || this.rows.length < 2) {
        return
      }
      this.sortable = Sortable.create(tbody, {
        animation: 150,
        handle: '.drag-handle',
        filter: '.el-switch, .el-button, .el-input',
        onEnd: evt => this.onSortEnd(evt)
      })
    },
    destroySortable() {
      if (this.sortable) {
        this.sortable.destroy()
        this.sortable = null
      }
    },
    onSortEnd(evt) {
      if (evt.oldIndex === evt.newIndex) {
        return
      }
      const list = this.rows.slice()
      const moved = list.splice(evt.oldIndex, 1)[0]
      list.splice(evt.newIndex, 0, moved)
      const ids = list.map(r => r.id)
      reorderCloudClients(ids).then(res => {
        this.$modal.msgSuccess(res.msg || '排序已保存')
      }).catch(() => {
      }).finally(() => {
        this.getList()
      })
    },
    onAllowSelectChange(val) {
      const apply = () => {
        this.allowSelectSaving = true
        setCloudClientAllowSelect(val).then(res => {
          this.$modal.msgSuccess(res.msg || '设置成功')
          this.getList()
        }).catch(() => {
          this.allowPlayerSelect = !val
        }).finally(() => {
          this.allowSelectSaving = false
        })
      }
      if (val) {
        apply()
        return
      }
      this.$confirm(
        '关闭后玩家访问 /cloud/ 将直接进入默认客户端，其它客户端页面不可访问。是否继续？',
        '禁止玩家自选客户端',
        { type: 'warning', confirmButtonText: '禁止自选', cancelButtonText: '取消' }
      ).then(apply).catch(() => {
        this.allowPlayerSelect = true
      })
    },
    openCreate() {
      this.editEditing = false
      this.editForm = emptyEditForm()
      this.editVisible = true
      if (this.cloudPackages.length === 0) this.loadPackages()
    },
    openEdit(row) {
      this.editEditing = true
      this.editForm = {
        id: row.id,
        name: row.name,
        address: formatAddress(row.ip, row.port, row.tls === true),
        packageId: row.packageId || '',
        enabled: row.enabled,
        aliasesText: (row.aliases || []).join(', '),
        pool: row.pool || '',
        adminScope: row.adminScope || ''
      }
      this.editVisible = true
      if (this.cloudPackages.length === 0) this.loadPackages()
    },
    async submitEdit() {
      const parsed = parseAddress(this.editForm.address)
      if (parsed.error) {
        this.$message.error(parsed.error)
        return
      }
      if (!this.editForm.packageId) {
        this.$message.warning('请选择云游戏客户端包')
        return
      }
      const payload = {
        name: this.editForm.name,
        ip: parsed.ip,
        port: parsed.port,
        tls: parsed.tls,
        packageId: this.editForm.packageId,
        enabled: this.editForm.enabled,
        aliases: (this.editForm.aliasesText || '')
          .split(/[,，\s]+/)
          .map(s => s.trim())
          .filter(s => s.length > 0),
        pool: (this.editForm.pool || '').trim(),
        adminScope: (this.editForm.adminScope || '').trim()
      }
      this.editSaving = true
      try {
        const res = this.editEditing
          ? await updateCloudClient(this.editForm.id, payload)
          : await createCloudClient(payload)
        this.$modal.msgSuccess(res.msg || '已保存')
        this.editVisible = false
        this.getList()
        // 地址就是绑定关系：保存完地址顺手认领，不让运维再点一次「绑定」。
        // 地址已被认领时不再推 —— 那等于把机器从别处抢过来，必须人工决定。
        this.bindAfterSave(this.formAddress(payload))
      } finally {
        this.editSaving = false
      }
    },
    bindAfterSave(address) {
      if (!address) return
      const ep = this.endpointOf(address)
      if (ep && this.bindings.some(b => this.endpointOf(b.address) === ep)) {
        return
      }
      requestCloudBinding(address).then(res => {
        this.$message.success(res.msg || '已向云机发起绑定')
        this.startBindPoll(address)
      }).catch(err => {
        this.$message.warning(
          '设备已保存，但绑定未完成：' +
            ((err && (err.msg || err.message)) || '云机未响应')
        )
      })
    },
    runtimeLabel(status) {
      return {
        online: '在线',
        offline: '离线',
        degraded: '健康异常',
        unauthorized: '密钥不符',
        unknown: '未探测'
      }[status] || '未探测'
    },
    runtimeTagType(status) {
      return {
        online: 'success',
        offline: 'danger',
        degraded: 'warning',
        unauthorized: 'warning',
        unknown: 'info'
      }[status] || 'info'
    },
    /** 别名对应的根路径短地址（服务端已把别名规范化成小写 ASCII / 中文原样）。 */
    rootEntry(alias) {
      return window.location.origin + '/cloud/' + alias
    },
    handleMore(command, row) {
      switch (command) {
        case 'push': this.openPush(row); break
        case 'default': this.handleSetDefault(row); break
        case 'key': this.handleUpdateKey(row); break
        case 'display': this.openDisplay(row); break
        case 'runtime': this.openRuntime(row); break
        case 'config': this.openMachineConfig(row); break
        case 'maintenance': this.openMaintenance(row); break
        case 'forceEnd': this.handleForceEnd(row); break
        case 'restart': this.handleRestart(row); break
        case 'openPage': this.openPage(row); break
        case 'copyEntry': this.copyText(liveUrl(row)); break
        default: break
      }
    },
    /**
     * 打开显示参数弹窗。row 为空 = 编辑全局默认。
     *
     * 编辑单机时先走 /resolve 拿"这台机器最终生效的值"（单机覆盖优先、未覆盖的字段回落
     * 全局），这样管理员看到的是真实生效结果，改完保存就落成这台机器的完整覆盖行 ——
     * 不会出现"只改了宽度、其余字段悄悄沿用旧全局"的歧义。
     */
    openDisplay(row) {
      this.displayClientId = row ? String(row.id) : ''
      this.displayClientName = row ? (row.name || row.id) : ''
      this.displayForm = emptyDisplayForm()
      this.displayVisible = true
      // 单机走 /resolve：它做"单机覆盖优先、未覆盖字段回落全局"的三层合并，管理员看到的
      // 就是这台机器下一次会话真正会生效的值。
      //
      // 曾经这里统一走 /list，再用 scope 命中不到就塞 defaults —— 那是**代码里的兜底常量**
      // （exclusive/0×0/always/2/120），不是管理员改过的全局行。结果：管理员把全局 GUI 缩放
      // 调成 3、帧率 200，点开某台没单独配置过的机器，弹窗仍显示 2 / 120，看着像"保存没生效"。
      if (this.displayClientId) {
        resolveCloudDisplay(this.displayClientId).then(res => {
          const profile = (res && res.data && res.data.profile) || null
          if (profile) this.fillDisplayForm(profile)
        }).catch(() => {})
        return
      }
      // 全局：优先用已落盘的那一行，没有才用代码兜底常量。
      listCloudDisplay().then(res => {
        const data = (res && res.data) || {}
        const rows = data.rows || []
        const hit = rows.find(r => String(r.scope) === '*')
        if (hit) this.fillDisplayForm(hit)
        else if (data.defaults) this.fillDisplayForm(data.defaults)
      }).catch(() => {})
    },
    fillDisplayForm(row) {
      this.displayForm = {
        model: row.model || 'exclusive',
        width: Number(row.width) || 0,
        height: Number(row.height) || 0,
        taskbar: row.taskbar || 'always',
        guiScale: Number(row.guiScale) || 2,
        maxFps: Number(row.maxFps) || 120
      }
    },
    saveDisplay() {
      if (this.displayForm.model === 'windowed' && this.displayForm.width > 0 && this.displayForm.height > 0) {
        // 只提醒不拦：窗口化 + 指定尺寸是合法调试组合，只是别让人以为它能盖住整屏
        this.$message.warning('窗口化 + 固定尺寸会留标题栏与边框，想铺满请选真全屏并把尺寸设成 0 × 0')
      }
      this.displaySaving = true
      saveCloudDisplay(this.displayClientId, this.displayForm).then(res => {
        this.$modal.msgSuccess((res && res.msg) || '已保存（下次会话生效）')
        this.displayVisible = false
      }).catch(() => {}).finally(() => {
        this.displaySaving = false
      })
    },
    resetDisplay() {
      if (!this.displayClientId) return
      this.$confirm('删除这台云机的单独配置，回落到全局默认？', '提示', { type: 'warning' }).then(() => {
        this.displaySaving = true
        resetCloudDisplay(this.displayClientId).then(res => {
          this.$modal.msgSuccess((res && res.msg) || '已回落到全局默认')
          this.displayVisible = false
        }).catch(() => {}).finally(() => {
          this.displaySaving = false
        })
      }).catch(() => {})
    },
    openRuntime(row) {
      this.runtimeClientId = row ? String(row.id) : ''
      this.runtimeClientName = row ? (row.name || row.id) : ''
      this.runtimeForm = emptyRuntimeForm()
      this.runtimeJavaInfo = null
      this.runtimeJavaProgress = null
      this.runtimeDeployPackageId = ''
      this.stopRuntimeJavaTimer()
      this.runtimeVisible = true
      resolveCloudRuntime(this.runtimeClientId).then(res => {
        const d = (res && res.data) || {}
        this.runtimeClientVersion = d.clientVersion || ''
        this.runtimeRecommendedJavaMajor = Number(d.recommendedJavaMajor) || 8
        this.runtimeRecommendedGameArgs = d.recommendedGameArgs || ''
        this.runtimeHasOverride = !!d.hasOverride
        this.fillRuntimeForm(d.profile || {})
        this.preselectRuntimeJavaPackage()
      }).catch(() => {})
      listClientPackages('java').then(res => {
        const data = res && res.data
        this.javaPackages = Array.isArray(data) ? data : ((data && data.rows) || [])
        this.preselectRuntimeJavaPackage()
      }).catch(() => {})
      if (this.runtimeClientId) {
        this.refreshRuntimeJava()
      }
    },
    fillRuntimeForm(row) {
      const d = emptyRuntimeForm()
      this.runtimeForm = {
        javaMajor: Number(row.javaMajor) || 0,
        heapMb: Number(row.heapMb) || d.heapMb,
        jvmArgs: row.jvmArgs || '',
        gameArgs: row.gameArgs || '',
        optRenderDistance: Number(row.optRenderDistance) || d.optRenderDistance,
        optFancyGraphics: row.optFancyGraphics !== undefined ? !!row.optFancyGraphics : d.optFancyGraphics,
        optEnableVsync: row.optEnableVsync !== undefined ? !!row.optEnableVsync : d.optEnableVsync,
        optPauseOnLostFocus: row.optPauseOnLostFocus !== undefined ? !!row.optPauseOnLostFocus : d.optPauseOnLostFocus,
        optOnboardAccessibility: row.optOnboardAccessibility !== undefined ? !!row.optOnboardAccessibility : d.optOnboardAccessibility,
        optionsExtra: row.optionsExtra || '',
        stopTimeoutSec: Number(row.stopTimeoutSec) || d.stopTimeoutSec,
        restartMax: row.restartMax !== undefined ? (Number(row.restartMax) || 0) : d.restartMax,
        restartBackoffSec: Number(row.restartBackoffSec) || d.restartBackoffSec,
        verifyClasses: row.verifyClasses !== undefined ? !!row.verifyClasses : d.verifyClasses,
        extractNatives: row.extractNatives !== undefined ? !!row.extractNatives : d.extractNatives,
        mainClass: row.mainClass || '',
        tweakClass: row.tweakClass || ''
      }
    },
    preselectRuntimeJavaPackage() {
      if (this.runtimeDeployPackageId) return
      const want = Number(this.runtimeEffectiveJavaMajorNow)
      const hit = this.runtimeJavaPackages.find(p => Number(p.javaMajor) === want)
      if (hit) this.runtimeDeployPackageId = String(hit.id)
    },
    runtimeErrText(err) {
      if (typeof err === 'string') return err
      return (err && err.message) || '请求失败，请稍后重试'
    },
    confirmSaveRuntimeRestart() {
      this.$confirm(
        '保存新运行参数并立即重启这台云机当前正在运行的客户端？玩家网页会出现「客户端发生改动，正在重启…」遮罩，重新进服后自动恢复画面。',
        '确认重启当前会话',
        { type: 'warning', confirmButtonText: '保存并重启', cancelButtonText: '取消' }
      ).then(() => this.saveRuntime(true)).catch(() => {})
    },
    saveRuntime(restart) {
      this.runtimeSaving = true
      saveCloudRuntime(this.runtimeClientId, this.runtimeForm, restart).then(res => {
        this.$modal.msgSuccess((res && res.msg) || (restart ? '已保存并重启当前会话' : '已保存（下次会话生效）'))
        this.runtimeVisible = false
      }).catch(err => {
        const msg = this.runtimeErrText(err)
        if (restart || msg.length > 30) {
          this.$alert(msg, restart ? '重启当前会话未完成' : '保存失败', { type: 'warning' }).catch(() => {})
        }
      }).finally(() => {
        this.runtimeSaving = false
      })
    },
    resetRuntime() {
      if (!this.runtimeClientId) return
      this.$confirm('删除这台云机的运行参数单独配置，回落到全局默认？', '提示', { type: 'warning' }).then(() => {
        this.runtimeSaving = true
        resetCloudRuntime(this.runtimeClientId).then(res => {
          this.$modal.msgSuccess((res && res.msg) || '已回落到全局默认')
          this.runtimeVisible = false
        }).catch(() => {}).finally(() => {
          this.runtimeSaving = false
        })
      }).catch(() => {})
    },
    stopRuntimeJavaTimer() {
      if (this.runtimeJavaTimer) {
        clearInterval(this.runtimeJavaTimer)
        this.runtimeJavaTimer = null
      }
      this.runtimeJavaWasRunning = false
      this.runtimeJavaPollFails = 0
    },
    loadDeployConfig() {
      getCloudDeployConfig().then(res => {
        const d = (res && res.data) || {}
        this.deployAllowSelectMethod = d.allowSelectMethod === true
        const ttl = Number(d.tempUrlTtlSeconds)
        if (ttl > 0) this.deployTempUrlTtlSeconds = ttl
      }).catch(() => {})
    },
    openDeployMethodDialog(action, targetLabel) {
      this.deployMethodAction = action
      this.deployMethodTargetLabel = targetLabel || ''
      this.deployMethodChoice = 'push'
      this.deployMethodVisible = true
    },
    confirmDeployMethod() {
      const mode = this.deployMethodChoice === 'temp-url' ? 'temp-url' : 'push'
      const action = this.deployMethodAction
      this.deployMethodVisible = false
      if (action === 'java') {
        this.doDeployRuntimeJava(mode)
      } else if (action === 'client') {
        this.doConfirmPush(mode)
      }
    },
    runtimeJavaStateLabel(state) {
      const map = {
        queued: '排队中',
        uploading: '上传中',
        downloading: '下载中',
        verifying: '校验中',
        extracting: '解压中',
        installing: '安装中',
        done: '已完成',
        failed: '失败',
        error: '失败',
        idle: '空闲'
      }
      return map[state] || state || '未知'
    },
    isRuntimeJavaRunning(pr) {
      if (!pr) return false
      if (pr.running === true) return true
      const st = String(pr.state || '').toLowerCase()
      return ['queued', 'pending', 'running', 'accepted', 'uploading', 'downloading', 'extracting', 'verifying', 'installing', 'starting'].indexOf(st) !== -1
    },
    refreshRuntimeJava() {
      if (!this.runtimeClientId) return
      this.runtimeJavaLoading = true
      getCloudRuntimeJava(this.runtimeClientId).then(res => {
        const info = (res && res.data) || null
        this.runtimeJavaInfo = info
        if (info && info.redeploy && (info.redeploy.state || info.redeploy.running)) {
          this.runtimeJavaProgress = info.redeploy
          if (this.isRuntimeJavaRunning(info.redeploy)) this.ensureRuntimeJavaPolling()
        }
      }).catch(() => {}).finally(() => {
        this.runtimeJavaLoading = false
      })
    },
    ensureRuntimeJavaPolling() {
      if (this.runtimeJavaTimer) return
      this.runtimeJavaWasRunning = true
      this.runtimeJavaPollFails = 0
      this.runtimeJavaTimer = setInterval(() => this.pollRuntimeJavaStatus(), 1500)
      this.pollRuntimeJavaStatus()
    },
    pollRuntimeJavaStatus() {
      if (!this.runtimeClientId || !this.runtimeVisible) {
        this.stopRuntimeJavaTimer()
        return
      }
      getCloudRuntimeJavaStatus(this.runtimeClientId).then(res => {
        this.runtimeJavaPollFails = 0
        const d = (res && res.data) || {}
        const pr = d.progress || null
        if (pr && (pr.state || pr.running)) {
          this.runtimeJavaProgress = pr
          const running = this.isRuntimeJavaRunning(pr)
          if (!running && this.runtimeJavaWasRunning) {
            this.runtimeJavaWasRunning = false
            this.stopRuntimeJavaTimer()
            this.refreshRuntimeJava()
            if (pr.state === 'done') {
              this.$modal.msgSuccess('Java ' + (pr.javaMajor || '') + ' 运行时已安装到 resources\\game\\minecraft\\java')
            } else if (pr.state === 'failed' || pr.state === 'error') {
              this.$alert(pr.error || 'Java 运行时下发失败', '下发失败', { type: 'error' }).catch(() => {})
            }
          }
        }
      }).catch(err => {
        // 查询的是 ERP 服务端任务接口，偶发网络抖动不应直接终止轮询；连续失败才提示并停下。
        this.runtimeJavaPollFails += 1
        if (this.runtimeJavaPollFails >= 5) {
          this.stopRuntimeJavaTimer()
          this.$alert(this.runtimeErrText(err), '查询下发任务进度失败', { type: 'warning' }).catch(() => {})
        }
      })
    },
    deployRuntimeJava() {
      if (!this.runtimeClientId || !this.runtimeDeployPackageId) return
      if (this.deployAllowSelectMethod) {
        this.openDeployMethodDialog('java',
          (this.runtimeClientName || ('云机 ' + this.runtimeClientId)) + ' · Java 运行时')
        return
      }
      this.doDeployRuntimeJava('push')
    },
    doDeployRuntimeJava(mode) {
      if (!this.runtimeClientId || !this.runtimeDeployPackageId) return
      this.runtimeJavaDeploying = true
      deployCloudRuntimeJava(this.runtimeClientId, this.runtimeDeployPackageId, this.runtimeDeployForce, mode).then(res => {
        const data = (res && res.data) || {}
        if (data.alreadyInstalled && !data.taskId) {
          this.$modal.msgSuccess((res && res.msg) || '云机已安装对应 Java 运行时')
          this.refreshRuntimeJava()
          return
        }
        this.$modal.msgSuccess((res && res.msg) || (mode === 'temp-url'
          ? '已创建临时下载任务，云机正在后台拉取'
          : '已创建下发任务，正在上传到云机'))
        const pr = data.progress || data.task || null
        if (pr) this.runtimeJavaProgress = pr
        this.ensureRuntimeJavaPolling()
      }).catch(err => {
        const msg = this.runtimeErrText(err)
        this.$alert(msg, 'Java 运行时下发未受理', { type: 'warning' }).catch(() => {})
      }).finally(() => {
        this.runtimeJavaDeploying = false
      })
    },
    /**
     * 打开「机器参数」：直接读云机上的 stream-config.toml。
     *
     * 与「显示参数」的分界要说清：显示参数是**游戏内**的（窗口形态、points、guiScale），
     * 由 ERP 存一份、会话前下发给云机；机器参数是**云机进程**自己的（端口、帧率、
     * 编码器、目录），只存在云机那台机器的文件里。以前改它必须 ssh 上去编辑 toml，
     * 这条入口就是为把这一步去掉。
     */
    openMachineConfig(row) {
      this.machineConfigClientId = row ? String(row.id) : ''
      this.machineConfigClientName = row ? (row.name || row.id) : ''
      this.machineConfigRows = []
      this.machineConfigSource = ''
      this.machineConfigRestart = false
      this.machineConfigVisible = true
      this.loadMachineConfig()
    },
    loadMachineConfig() {
      if (!this.machineConfigClientId) return
      this.machineConfigLoading = true
      getCloudMachineConfig(this.machineConfigClientId).then(res => {
        // 后端原样透传云机 JSON（Java 侧没有 JSON 库，这里 parse 一次就够）。
        let parsed = null
        try {
          parsed = JSON.parse((res && res.data) || '')
        } catch (e) {
          parsed = null
        }
        if (!parsed || !parsed.config) {
          this.$message.error('云机返回的配置无法解析')
          return
        }
        const cfg = parsed.config
        this.machineConfigSource = cfg.source || ''
        this.machineConfigRestart = cfg.restart_required === true
        this.machineConfigRows = (cfg.keys || []).map(k => {
          const writable = k.writable !== false
          const origin = k.raw === null || k.raw === undefined ? '' : String(k.raw)
          // 密钥类云机标了 writable=true（它确实是 restart 档），但读回来的 raw 是 "***"。
          // 一旦让它进输入框，管理员点保存就会把字面量 *** 写进口令位、当场把云机锁死 ——
          // 所以这里必须把 secret 从"可编辑"里摘出去，密钥只走「密钥」入口。
          const editable = writable && k.secret !== true
          return {
            name: k.name,
            brief: k.brief || '',
            shown: k.value === null || k.value === undefined ? '' : String(k.value),
            source: k.source,
            tier: k.tier,
            writable,
            editable,
            // 不可写的原因由这里给：云机只说"能不能写"，不说"为什么"，而管理员需要后者。
            reason: editable ? '' : this.machineConfigReason(k),
            origin,
            edit: origin
          }
        })
      }).catch(() => {}).finally(() => {
        this.machineConfigLoading = false
      })
    },
    machineConfigReason(k) {
      if (k.secret) {
        return '密钥类不在页面改：用「密钥」入口（它把新口令写进这台设备的 cloud_key 并立刻重新探测；绑定台账里的口令由云机回调维护，不在那里改）。（读接口只回占位符，不回明文）'
      }
      if (k.tier === 'bootstrap') {
        return '改这一项要动云机安装布局（目录 / 证书位置），HTTP 改配置会被云机拒绝，只能在云机侧迁移。'
      }
      if (k.tier === 'derived') {
        return '这一项在绑定时由服务端派生写入，手改会被下一次绑定覆盖。'
      }
      return '云机标记为不可写。'
    },
    /**
     * 保存一个键。
     *
     * 保存完重新读一遍：值、来源（文件/默认）、restart_required 都在云机那边算，
     * 前端自己把它们改掉就变成第二份真相了。
     */
    saveMachineKey(row) {
      if (!row || !row.editable) return
      this.machineConfigSavingKey = row.name
      setCloudMachineConfig(this.machineConfigClientId, row.name, row.edit).then(res => {
        this.$modal.msgSuccess((res && res.msg) || '已保存')
        this.loadMachineConfig()
      }).catch(() => {}).finally(() => {
        this.machineConfigSavingKey = ''
      })
    },
    // ===== #10 云机网页维护中心 =====
    openMaintenance(row) {
      this.maintClientId = row ? String(row.id) : ''
      this.maintClientName = row ? (row.name || row.id) : ''
      this.maintBase = ''
      this.maintTab = 'overview'
      this.maintOverview = null
      this.maintConfigRows = []
      this.maintLogName = 'agent.log'
      this.maintLogFiles = ['agent.log', 'stream-server.log']
      this.maintLogText = ''
      this.maintOpsOut = ''
      this.maintAuditText = ''
      this.maintActionOut = ''
      this.maintVisible = true
      this.loadMaintenanceLink()
      this.refreshMaintenance()
    },
    closeMaintenance() {
      this.maintClientId = ''
      this.maintOverview = null
      this.maintConfigRows = []
      this.maintLogText = ''
      this.maintOpsOut = ''
      this.maintAuditText = ''
      this.maintActionOut = ''
    },
    loadMaintenanceLink() {
      if (!this.maintClientId) return
      this.maintLinkLoading = true
      getCloudMaintenanceLink(this.maintClientId).then(res => {
        const d = (res && res.data) || {}
        this.maintBase = d.base || ''
      }).catch(() => {}).finally(() => {
        this.maintLinkLoading = false
      })
    },
    openMaintenancePage() {
      if (!this.maintClientId) return
      this.maintLinkLoading = true
      getCloudMaintenanceLink(this.maintClientId).then(res => {
        const url = res && res.data && res.data.url
        if (!url) {
          this.$message.error('未生成维护页地址')
          return
        }
        window.open(url, '_blank', 'noopener,noreferrer')
      }).catch(() => {}).finally(() => {
        this.maintLinkLoading = false
      })
    },
    onMaintTabClick() {
      if (!this.maintClientId) return
      if (this.maintTab === 'config') this.loadMaintConfig()
      else if (this.maintTab === 'logs') this.loadMaintLogs()
      else if (this.maintTab === 'audit') this.loadMaintAudit()
    },
    callMaint(api, params) {
      return cloudMaintenanceProxy(this.maintClientId, api, params).then(res => {
        const raw = res && res.data
        if (typeof raw === 'string') {
          try {
            return JSON.parse(raw)
          } catch (e) {
            return { ok: true, raw }
          }
        }
        return raw || {}
      })
    },
    maintPretty(v) {
      if (v === null || v === undefined || v === '') return '（暂无数据）'
      if (typeof v === 'string') return v
      try {
        return JSON.stringify(v, null, 2)
      } catch (e) {
        return String(v)
      }
    },
    maintTextOf(parsed) {
      if (!parsed) return ''
      const parts = []
      if (parsed.stdout) parts.push(parsed.stdout)
      if (parsed.stderr) parts.push('[stderr]\n' + parsed.stderr)
      if (!parts.length) return this.maintPretty(parsed)
      return parts.join('\n')
    },
    refreshMaintenance() {
      if (!this.maintClientId) return
      this.maintLoading = true
      this.callMaint('overview').then(data => {
        this.maintOverview = data
        const files = (data && data.overview && data.overview.logs && data.overview.logs.files) ||
          (data && data.logs && data.logs.files) || []
        if (Array.isArray(files) && files.length) {
          const names = files.map(f => typeof f === 'string' ? f : (f.name || f.file)).filter(Boolean)
          if (names.length) {
            this.maintLogFiles = names
            if (names.indexOf(this.maintLogName) === -1) this.maintLogName = names[0]
          }
        }
        if (this.maintTab === 'config') this.loadMaintConfig()
        if (this.maintTab === 'logs') this.loadMaintLogs()
        if (this.maintTab === 'audit') this.loadMaintAudit()
      }).catch(() => {}).finally(() => {
        this.maintLoading = false
      })
    },
    loadMaintConfig() {
      this.maintLoading = true
      this.callMaint('config').then(data => {
        // agent 返回 {ok,exit,data:<stream-server config-get 的 JSON>}，
        // 也兼容旧形状 {ok,config:{keys:[...]}}。
        let cfg = (data && data.config) || (data && data.data) || {}
        if (typeof cfg === 'string') {
          try { cfg = JSON.parse(cfg) } catch (e) { cfg = {} }
        }
        if (Array.isArray(cfg)) {
          rows = cfg.map(k => {
            const v = k.value === null || k.value === undefined ? '' : String(k.value)
            return { name: k.name, value: v, edit: v, secret: k.secret === true }
          }).filter(r => !r.secret)
        } else if (Array.isArray(cfg.keys)) {
          rows = cfg.keys.map(k => {
            const v = k.value === null || k.value === undefined ? '' : String(k.value)
            return { name: k.name, value: v, edit: v, secret: k.secret === true }
          }).filter(r => !r.secret)
        } else if (cfg && typeof cfg === 'object') {
          rows = Object.keys(cfg).filter(k => k !== 'source' && k !== 'restart_required').map(k => ({
            name: k,
            value: cfg[k] === null || cfg[k] === undefined ? '' : String(cfg[k]),
            edit: cfg[k] === null || cfg[k] === undefined ? '' : String(cfg[k]),
            secret: false
          }))
        }
        this.maintConfigRows = rows
        this.maintActionOut = ''
      }).catch(() => {}).finally(() => {
        this.maintLoading = false
      })
    },
    saveMaintConfig(row) {
      if (!row || this.maintBusy) return
      this.maintBusy = true
      this.callMaint('config/set', { name: row.name, value: row.edit }).then(data => {
        this.maintActionOut = this.maintTextOf(data)
        this.$message.success('已保存：' + row.name)
        this.loadMaintConfig()
      }).catch(() => {}).finally(() => {
        this.maintBusy = false
      })
    },
    loadMaintLogs() {
      this.maintLoading = true
      const lines = Number(this.maintLogLines) > 0 ? Number(this.maintLogLines) : 200
      this.callMaint('logs', { name: this.maintLogName || 'agent.log', lines }).then(data => {
        const files = (data && data.files) || []
        if (Array.isArray(files) && files.length) this.maintLogFiles = files
        this.maintLogText = (data && data.text) || (data && data.error) || ''
      }).catch(() => {}).finally(() => {
        this.maintLoading = false
      })
    },
    downloadMaintText(name, text) {
      const blob = new Blob([text || ''], { type: 'text/plain;charset=utf-8' })
      const url = URL.createObjectURL(blob)
      const a = document.createElement('a')
      a.href = url
      a.download = name || 'agent.log'
      document.body.appendChild(a)
      a.click()
      document.body.removeChild(a)
      URL.revokeObjectURL(url)
    },
    maintService(action) {
      const label = action === 'start' ? '启动' : (action === 'stop' ? '停止' : '重启')
      this.$confirm(`确认${label}云机上的 stream-server 服务？`, '服务控制', { type: 'warning' }).then(() => {
        this.maintBusy = true
        this.callMaint('service', { value: action }).then(data => {
          this.maintActionOut = this.maintTextOf(data)
          this.$message.success(`已执行：${label}服务`)
          this.refreshMaintenance()
        }).catch(() => {}).finally(() => {
          this.maintBusy = false
        })
      }).catch(() => {})
    },
    maintUnbind() {
      this.$confirm('解绑后该云机与当前服务器的绑定会解除，未配置显式令牌时维护页会重新开放。确认继续？', '解绑云机', { type: 'warning' }).then(() => {
        this.maintBusy = true
        this.callMaint('binding/unbind').then(data => {
          this.maintActionOut = this.maintTextOf(data)
          this.$message.success('已解绑')
          this.refreshMaintenance()
        }).catch(() => {}).finally(() => {
          this.maintBusy = false
        })
      }).catch(() => {})
    },
    maintClearEnv() {
      this.$confirm('将清理云机运行环境（saves 非 default 目录、非当前实例 json、session 文件；保留 clients 与 Java）。确认清理？', '清理运行环境', { type: 'warning' }).then(() => {
        this.maintBusy = true
        this.callMaint('env/clear').then(data => {
          this.maintActionOut = this.maintTextOf(data)
          this.$message.success('已清理运行环境')
          this.refreshMaintenance()
        }).catch(() => {}).finally(() => {
          this.maintBusy = false
        })
      }).catch(() => {})
    },
    maintDiagnose() {
      this.maintBusy = true
      this.callMaint('diagnose').then(data => {
        this.maintOpsOut = this.maintTextOf(data)
      }).catch(() => {}).finally(() => {
        this.maintBusy = false
      })
    },
    maintUpdateCheck() {
      this.maintBusy = true
      this.callMaint('update/check').then(data => {
        this.maintOpsOut = this.maintTextOf(data)
      }).catch(() => {}).finally(() => {
        this.maintBusy = false
      })
    },
    maintUpdateApply() {
      this.$confirm('确认在云机上应用可用更新？更新过程中 stream-server 可能重启。', '应用更新', { type: 'warning' }).then(() => {
        this.maintBusy = true
        this.callMaint('update/apply').then(data => {
          this.maintOpsOut = this.maintTextOf(data)
          this.$message.success('更新指令已执行')
        }).catch(() => {}).finally(() => {
          this.maintBusy = false
        })
      }).catch(() => {})
    },
    loadMaintAudit() {
      this.maintLoading = true
      this.callMaint('audit').then(data => {
        this.maintAuditText = (data && data.text) || this.maintPretty(data)
      }).catch(() => {}).finally(() => {
        this.maintLoading = false
      })
    },
    openPush(row) {
      this.pushTarget = row
      // 不预选任何包：下发哪个版本由管理员在弹窗里显式选择。
      this.pushPackageId = ''
      this.pushVisible = true
      if (this.cloudPackages.length === 0) this.loadPackages()
    },
    confirmPush() {
      if (!this.pushPackageId) {
        this.$message.warning('请选择要下发的客户端包')
        return
      }
      if (!this.pushPackage) {
        this.$message.warning('选择的客户端包不存在或已停用')
        return
      }
      if (this.deployAllowSelectMethod) {
        this.openDeployMethodDialog('client',
          (this.pushTarget.name || ('云机 ' + this.pushTarget.id)) + ' · 客户端包 ' + (this.pushPackage.version || this.pushPackage.id))
        return
      }
      this.doConfirmPush('push')
    },
    doConfirmPush(mode) {
      this.pushingId = String(this.pushTarget.id)
      pushCloudClientUpdate(this.pushTarget.id, this.pushPackageId, mode).then(res => {
        this.$modal.msgSuccess(res.msg || '已开始下发')
        this.pushVisible = false
        this.getList({ quiet: true })
        this.startUpdatePoll()
      }).catch(() => {}).finally(() => {
        this.pushingId = ''
      })
    },
    progressStatus(phase) {
      if (phase === 'done') return 'success'
      if (phase === 'failed') return 'exception'
      return ''
    },
    phaseLabel(row) {
      const map = {
        queued: '排队中',
        accepted: '云机已受理',
        uploading: '上传中',
        downloading: '下载中',
        verifying: '校验中',
        extracting: '解包中',
        swapping: '切换目录',
        installing: '安装中',
        done: '完成',
        failed: '失败'
      }
      const base = map[row.updatePhase] || row.updatePhase
      if (row.updatePhase === 'failed' && row.updateError) return base + '：' + row.updateError
      if (row.updatePhase === 'downloading' || row.updatePhase === 'uploading') {
        const mb = (Number(row.updateBytes || 0) / 1048576).toFixed(1)
        const total = row.updateTotal ? (Number(row.updateTotal) / 1048576).toFixed(1) + ' MB' : '?'
        const speed = row.updateSpeedBps ? (Number(row.updateSpeedBps) / 1048576).toFixed(1) + ' MB/s' : ''
        const modeHint = row.updateUrlHost ? ' · ' + row.updateUrlHost : ''
        return `${mb}/${total} ${speed}${modeHint}`.trim()
      }
      if (Number(row.updatePercent) > 0) return base + ' ' + row.updatePercent + '%'
      return base
    },
    handleRefresh(row) {
      if (!row.address) {
        this.$message.error('该条目未配置设备地址（ip:port）')
        return
      }
      this.refreshingId = String(row.id)
      refreshCloudClient(row.id).then(res => {
        const msg = (res && res.msg) || '刷新完成'
        if (row.source !== 'url') {
          return msg
        }
        // 原「刷新进度」并入「刷新」：远端包条目顺带拉一次云机下载进度。
        return refreshCloudClientProgress(row.id)
          .then(pr => msg + ((pr && pr.msg) ? '，' + pr.msg : ''))
          .catch(() => msg)
      }).then(msg => {
        this.$modal.msgSuccess(msg)
        this.getList()
      }).catch(() => {
      }).finally(() => {
        this.refreshingId = ''
      })
    },
    handleRefreshAll() {
      this.refreshingAll = true
      refreshAllCloudClients(this.scope).then(res => {
        this.$modal.msgSuccess(res.msg || '全部刷新完成')
        this.getList()
      }).catch(() => {
      }).finally(() => {
        this.refreshingAll = false
      })
    },
    handleUpdateKey(row) {
      const target = row.address ? `${row.id}（${row.address}）` : `${row.id}（未上报地址）`
      this.$prompt(
        `为设备 ${target} 输入访问口令（即 stream-setting 中的“访问口令”：探针与直播转发按 Authorization: Bearer 校验，云机 agent 按 X-Cloud-Key 校验）`,
        '更新共享密钥',
        {
          confirmButtonText: '验证并更新',
          cancelButtonText: '取消',
          inputPlaceholder: '粘贴访问口令',
          inputValidator: value => (value && value.trim() ? true : '密钥不能为空')
        }
      ).then(({ value }) => {
        updateCloudClientKey(row.id, value.trim()).then(res => {
          this.$modal.msgSuccess(res.msg || '密钥已更新')
          this.getList()
        })
      }).catch(() => {})
    },
    onToggle(row, val) {
      setCloudClientEnabled(row.id, val).then(res => {
        this.$modal.msgSuccess(res.msg || '操作成功')
        this.getList()
      }).catch(() => {
        row.enabled = !val
      })
    },
    handleSetDefault(row) {
      setDefaultCloudClient(row.id).then(res => {
        this.$modal.msgSuccess(res.msg || '已设为默认')
        this.getList()
      })
    },
    handleForceEnd(row) {
      this.$prompt(
        `强制结束 ${row.id}（${row.name}）当前的全部会话，并让云机停止游戏。原因可留空：`,
        '强制结束会话',
        {
          confirmButtonText: '强制结束',
          cancelButtonText: '取消',
          inputPlaceholder: '可留空',
          inputType: 'textarea'
        }
      ).then(({ value }) => {
        forceEndCloudClientSession(row.id, (value || '').trim()).then(res => {
          const data = res.data || {}
          if (data.partial) {
            this.$message.warning(res.msg || '远端未确认，删除/重启已被锁定')
          } else {
            this.$modal.msgSuccess(res.msg || '已强制结束')
          }
          this.getList()
        })
      }).catch(() => {})
    },
    handleRestart(row) {
      this.$confirm(
        `确认重启 ${row.id}（${row.name}）上的游戏？` +
          '该机器必须处于空闲且没有“结束未确认”标记。',
        '重启游戏',
        { type: 'warning', confirmButtonText: '重启', cancelButtonText: '取消' }
      ).then(() => {
        restartCloudClientGame(row.id).then(res => {
          this.$modal.msgSuccess(res.msg || '重启指令已发送')
          setTimeout(this.getList, 3000)
        })
      }).catch(() => {})
    },
    handleDelete(row) {
      if (row.busy || row.endUnconfirmed) {
        this.$message.error('云机占用中或上一轮结束未确认，不能删除')
        return
      }
      this.$confirm(
        `删除 ${row.id}（${row.name}）后，该 ID 不会复用；云机重新上报会生成新 ID 并进入“未分配”。` +
          '旧 ID 的页面/别名/直播前缀会一并清理。',
        '删除确认',
        { type: 'warning', confirmButtonText: '删除旧记录', cancelButtonText: '取消' }
      ).then(() => {
        const binding = this.bindingOf(row)
        const removeRecord = () => deleteCloudClient(row.id).then(res => {
          this.$modal.msgSuccess(res.msg || '已删除')
          this.getList()
        })
        if (!binding) {
          return removeRecord()
        }
        // 先解约再删设备：反过来的话，页面上就再也没有入口能通知这台云机，
        // 它会一直以为"我归属于某服"，而那个服已经不认识它。
        return releaseCloudBinding(binding.id).then(removeRecord).catch(err => {
          this.$message.error(
            '解约通知未送达，设备未删除：' +
              ((err && (err.msg || err.message)) || '云机未响应')
          )
        })
      }).catch(() => {})
    },
    openPage(row) {
      window.open(row.pagePath, '_blank')
    },
    /** 玩家入口完整链接：跳转页由服务端补 token，这里不需要暴露密钥。 */
    liveUrl(row) {
      return window.location.origin + (row.pagePath || '')
    },
    copyText(text) {
      if (!text) {
        return
      }
      const fallback = () => {
        const input = document.createElement('textarea')
        input.value = text
        input.style.position = 'fixed'
        input.style.opacity = '0'
        document.body.appendChild(input)
        input.select()
        try {
          document.execCommand('copy')
          this.$modal.msgSuccess('链接已复制')
        } catch (e) {
          this.$message.error('复制失败，请手动复制：' + text)
        }
        document.body.removeChild(input)
      }
      if (navigator.clipboard && window.isSecureContext) {
        navigator.clipboard.writeText(text).then(() => {
          this.$modal.msgSuccess('链接已复制')
        }).catch(fallback)
        return
      }
      fallback()
    }
  }
}
</script>

<style scoped>
.mb8 {
  margin-bottom: 8px;
}
.entry-hint {
  font-size: 12px;
  color: #909399;
  line-height: 28px;
}
.drag-handle {
  cursor: move;
  color: #909399;
  font-size: 16px;
}
.drag-handle:hover {
  color: #409eff;
}
.runtime-hint {
  margin-top: 2px;
  font-size: 11px;
  color: #909399;
}
.live-path {
  display: inline-block;
  max-width: 150px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  vertical-align: middle;
  margin: 0 4px;
  font-size: 12px;
  color: #909399;
}
.form-hint {
  margin-top: 4px;
  font-size: 12px;
  color: #909399;
}
.runtime-opt-switches {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 16px;
}
.reason {
  display: inline-block;
  max-width: 200px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  vertical-align: middle;
  font-size: 12px;
  color: #e6a23c;
}
.alias-link {
  display: inline-block;
  margin: 0 6px 2px 0;
  font-size: 12px;
  color: #409eff;
  text-decoration: none;
}
.alias-link:hover {
  text-decoration: underline;
}
.ver-line {
  font-size: 12px;
  color: #606266;
  line-height: 20px;
  text-align: left;
}
.push-detail {
  padding: 8px 12px;
  border: 1px solid #ebeef5;
  border-radius: 4px;
  background: #fafafa;
  font-size: 12px;
  line-height: 20px;
  color: #606266;
  word-break: break-all;
}
.more-actions {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
}
.mc-bar {
  font-size: 12px;
  color: #909399;
  line-height: 28px;
  overflow: hidden;
}
.mc-source {
  margin-right: 8px;
  word-break: break-all;
}
.mc-mono {
  font-family: Consolas, Monaco, monospace;
  font-size: 12px;
}
.mc-brief {
  font-size: 12px;
  color: #606266;
  line-height: 18px;
}
.more-actions .el-button {
  margin: 0;
  padding: 4px 0;
}
.maint-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  margin-bottom: 10px;
}
.maint-pre {
  margin: 0;
  padding: 10px 12px;
  max-height: 430px;
  overflow: auto;
  background: #1e1e1e;
  color: #d4d4d4;
  border-radius: 4px;
  font-size: 12px;
  line-height: 1.5;
  white-space: pre-wrap;
  word-break: break-all;
}
</style>
