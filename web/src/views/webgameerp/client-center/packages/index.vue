<template>
  <div class="app-container">
    <el-alert
      type="info"
      :closable="false"
      show-icon
      title="客户端管理：统一登记 Eagler 客户端包与云游戏客户端包。Eagler 客户端、云游戏设备都从这里选择制品；云游戏“下发更新”由管理员在弹窗中自行选择包，不再维护预选项。"
      style="margin-bottom: 12px"
    />

    <el-row :gutter="10" class="mb8">
      <el-col :span="1.5">
        <el-button type="primary" icon="el-icon-refresh" size="mini" :loading="loading" @click="getList">刷新</el-button>
      </el-col>
      <el-col :span="1.5">
        <el-button type="success" icon="el-icon-upload2" size="mini" @click="openUpload">上传制品</el-button>
      </el-col>
      <el-col :span="8">
        <el-radio-group v-model="activeType" size="mini">
          <el-radio-button label="all">全部</el-radio-button>
          <el-radio-button label="eagler">Eagler</el-radio-button>
          <el-radio-button label="cloud">云游戏</el-radio-button>
          <el-radio-button label="java">Java 运行时</el-radio-button>
        </el-radio-group>
      </el-col>
    </el-row>

    <el-table v-loading="loading" :data="displayRows" size="small">
      <el-table-column label="类型" align="center" width="130">
        <template slot-scope="scope">
          <el-tag
            :type="scope.row.type === 'eagler' ? 'warning' : (scope.row.type === 'java' ? 'danger' : 'success')"
            size="mini"
          >
            {{ scope.row.type === 'eagler' ? 'Eagler' : (scope.row.type === 'java' ? ('Java ' + (scope.row.javaMajor || '?')) : '云游戏') }}
          </el-tag>
          <el-tag v-if="scope.row.link" type="primary" size="mini" style="margin-left: 4px">直链</el-tag>
          <el-tag v-else-if="scope.row.source === 'external'" type="info" size="mini" style="margin-left: 4px">外链</el-tag>
          <el-tag v-else-if="scope.row.source === 'builtin'" type="info" size="mini" style="margin-left: 4px">内置</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="名称" align="center" prop="name" min-width="150" show-overflow-tooltip />
      <el-table-column label="版本 / 安装目录" align="center" prop="version" min-width="170" show-overflow-tooltip>
        <template slot-scope="scope">
          <template v-if="scope.row.type === 'java'">
            <div>{{ scope.row.version || ('JDK ' + scope.row.javaMajor) }}</div>
            <div style="font-size: 11px; color: #909399">resources/game/minecraft/java/jdk-{{ scope.row.javaMajor }}</div>
          </template>
          <span v-else>{{ scope.row.version }}</span>
        </template>
      </el-table-column>
      <el-table-column label="大小" align="center" width="130">
        <template slot-scope="scope">
          {{ formatSize(scope.row.size) }}
          <!-- #126: 超过网关安全水位（200 MB）的云游戏包，自动下发会 502，提示手动投放 -->
          <el-tooltip
            v-if="scope.row.type === 'cloud' && Number(scope.row.size || 0) > 200 * 1024 * 1024"
            content="大包：经网关自动下发易 502（网关整包读进内存 OOM）。建议把解压目录直接拷到云机的 resources\game\minecraft\clients\<解包目录>（精确路径见「云游戏设备 → 下发更新」弹窗）。"
            placement="top"
          >
            <el-tag type="danger" size="mini" style="margin-left: 4px">大包</el-tag>
          </el-tooltip>
        </template>
      </el-table-column>
      <el-table-column label="校验" align="center" width="95">
        <template slot-scope="scope">
          <el-tag v-if="scope.row.sha256Source === 'auto'" type="warning" size="mini">已回填</el-tag>
          <el-tag v-else-if="scope.row.sha256" type="success" size="mini">已校验</el-tag>
          <el-tag v-else-if="scope.row.link" type="danger" size="mini">未校验</el-tag>
          <span v-else>—</span>
        </template>
      </el-table-column>
      <el-table-column label="状态" align="center" width="75">
        <template slot-scope="scope">
          <el-tag :type="scope.row.enabled ? 'success' : 'info'" size="mini">
            {{ scope.row.enabled ? '启用' : '停用' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" align="center" width="300">
        <template slot-scope="scope">
          <el-button
            v-if="scope.row.link"
            type="text"
            size="mini"
            @click="probeRow(scope.row)"
          >探测</el-button>
          <el-button
            v-if="scope.row.link && scope.row.feedUrl"
            type="text"
            size="mini"
            @click="checkFeed(scope.row)"
          >检查发布源</el-button>
          <el-button
            v-if="scope.row.source === 'external' && scope.row.externalUrl && !scope.row.link"
            type="text"
            size="mini"
            @click="openExternal(scope.row)"
          >打开外链</el-button>
          <el-button type="text" size="mini" @click="openEdit(scope.row)">编辑</el-button>
          <el-button
            type="text"
            size="mini"
            :disabled="scope.row.source === 'builtin' || (scope.row.type === 'eagler' && scope.row.referenceCount > 0)"
            @click="toggleEnabled(scope.row)"
          >{{ scope.row.enabled ? '停用' : '启用' }}</el-button>
          <el-button
            type="text"
            size="mini"
            style="color: #f56c6c"
            :disabled="scope.row.source === 'builtin' || (scope.row.type === 'eagler' && scope.row.referenceCount > 0)"
            @click="remove(scope.row)"
          >删除</el-button>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog
      title="上传制品"
      :visible.sync="uploadVisible"
      width="580px"
      :close-on-click-modal="false"
      @closed="onUploadDialogClosed"
    >
      <el-form label-width="110px" size="small">
        <el-form-item label="制品类型">
          <el-radio-group v-model="form.type" :disabled="uploading" @change="onTypeChange">
            <el-radio-button label="eagler">Eagler 客户端</el-radio-button>
            <el-radio-button label="cloud">云游戏客户端</el-radio-button>
            <el-radio-button label="java">Java 运行时</el-radio-button>
          </el-radio-group>
          <div class="el-upload__tip">类型保存后不可修改；换类型请重新上传。</div>
        </el-form-item>

        <el-form-item v-if="form.type === 'eagler'" label="Eagler 来源">
          <el-radio-group v-model="form.eaglerSource" :disabled="uploading" @change="onEaglerSourceChange">
            <el-radio label="file">上传文件</el-radio>
            <el-radio label="external">登记外链</el-radio>
          </el-radio-group>
        </el-form-item>

        <el-form-item v-if="form.type === 'cloud'" label="云游戏来源">
          <el-radio-group v-model="form.cloudSource" :disabled="uploading" @change="onCloudSourceChange">
            <el-radio label="file">上传文件</el-radio>
            <el-radio label="link">公网直链</el-radio>
          </el-radio-group>
          <div class="el-upload__tip">直链由云机自己下载，不受上传体积限制；首次下载成功后会自动回填 sha256。</div>
        </el-form-item>

        <el-form-item v-if="form.type === 'java'" label="运行时来源">
          <el-radio-group v-model="form.javaSource" :disabled="uploading">
            <el-radio label="file">上传 zip 包</el-radio>
            <el-radio label="link">公网/内网直链</el-radio>
          </el-radio-group>
          <div class="el-upload__tip">
            zip 内须含 JDK 目录（顶层 jdk-&lt;主版本&gt;/ 或一层包装目录），里面有 release 与 bin/javaw.exe。
            下发安装到云机 resources/game/minecraft/java/jdk-&lt;主版本&gt;。
          </div>
        </el-form-item>

        <el-form-item v-if="form.type === 'java'" label="Java 主版本">
          <el-input-number v-model="form.javaMajor" :min="5" :max="100" :step="1" :disabled="uploading" style="width: 150px" />
          <div class="el-upload__tip">如 8 / 17 / 21 / 25；上传 zip 时服务端会自动核验 release 的 JAVA_VERSION 与主版本一致。</div>
        </el-form-item>

        <el-form-item v-if="showFilePicker" :label="form.type === 'java' ? 'JDK zip 包' : '客户端文件'">
          <el-upload
            ref="upload"
            action="#"
            :auto-upload="false"
            :limit="1"
            :file-list="fileList"
            :accept="accept"
            :on-change="onFileChange"
            :on-remove="onFileRemove"
          >
            <el-button size="small" icon="el-icon-folder-opened">选择文件</el-button>
            <div slot="tip" class="el-upload__tip">{{ uploadTip }}</div>
          </el-upload>
        </el-form-item>

        <el-form-item v-if="isExternal" :label="form.type === 'java' ? 'JDK zip 直链' : '直链地址'">
          <el-input
            v-model="form.externalUrl"
            :placeholder="form.type === 'java' ? 'https://example.com/OpenJDK21U.zip' : (form.type === 'cloud' ? 'https://cdn.example.com/minecraft-client.zip' : 'https://example.com/eagler/index.html')"
          />
          <div class="el-upload__tip">只填一个链接即可：名称、大小自动取；sha256 首次下载后会自动回填（也可在下边手填固定）。</div>
        </el-form-item>

        <el-form-item v-if="form.type === 'java' && form.javaSource === 'link'" label="sha256（可选）">
          <el-input v-model="form.sha256" placeholder="64 位十六进制；留空则由首次下载自动回填" />
          <div class="el-upload__tip">强烈建议填写官方 Temurin 等发行页给出的 SHA256，云机下载后会校验防损坏/篡改。</div>
        </el-form-item>

        <el-form-item v-if="form.type === 'cloud' && form.cloudSource === 'link'" label="发布源（可选）">
          <el-input v-model="form.feedUrl" placeholder="https://cdn.example.com/clients/latest.json" />
          <div class="el-upload__tip">填了以后按 latest.json 自动发现新版本；留空则只按直链内容派生版本号。</div>
        </el-form-item>

        <el-form-item label="名称">
          <el-input v-model="form.name" :placeholder="form.type === 'java' ? '例如 Temurin JDK 21' : '例如 1.12.2 整合包 / 1.8.9 Eagler'" />
        </el-form-item>
        <el-form-item label="版本">
          <el-input v-model="form.version" :placeholder="form.type === 'java' ? ('留空默认 JDK ' + form.javaMajor) : (form.type === 'cloud' && form.cloudSource === 'file' ? '留空默认等于解包目录；也可自定义显示版本' : '留空 = 由上游内容自动派生（直链推荐留空）')" />
        </el-form-item>
        <el-form-item v-if="form.type === 'cloud'" label="解包目录" required>
          <el-autocomplete
            v-if="form.cloudSource === 'file'"
            v-model="form.targetDir"
            :disabled="uploading"
            :fetch-suggestions="queryTargetDirSuggestions"
            clearable
            placeholder="选择 zip 内发现的版本目录，或直接输入（必填）"
            style="width: 100%"
          />
          <el-input
            v-else
            v-model="form.targetDir"
            :disabled="uploading"
            placeholder="例如 1.12.2-Forge_14.23.5.2864（必填）"
          />
          <div class="el-upload__tip" style="line-height: 1.7; margin-top: 4px">
            解包目录是云机落盘客户端时使用的目录名，也是启动时读取的版本名：zip 解压后会放到
            <code>&lt;云机安装根&gt;\resources\game\minecraft\clients\&lt;解包目录&gt;</code>，并作为
            <code>game.version</code> 启动。它必须与压缩包内
            <code>versions\&lt;解包目录&gt;\&lt;解包目录&gt;.json</code> 的目录名完全一致
            （例如 <code>1.12.2-Forge_14.23.5.2864</code>，不能填成原版 <code>1.12.2</code>）。
            填错会导致云机找不到版本 JSON、进服时报 409。
          </div>
          <div v-if="form.cloudSource === 'file'" class="el-upload__tip" style="line-height: 1.6; margin-top: 4px">
            <span v-if="scanningVersions">正在读取压缩包 versions/ 目录…</span>
            <span v-else-if="versionScanMessage">{{ versionScanMessage }}</span>
            <span v-else>选择客户端 zip 后，会自动扫描压缩包内 versions/&lt;版本目录&gt; 供选择；也可以不选，直接手动输入。</span>
          </div>
          <div v-else class="el-upload__tip" style="line-height: 1.6; margin-top: 4px">
            直链无法在上传前扫描 zip 内容，请按压缩包实际的 versions/&lt;版本目录&gt; 名称填写（必填）。
          </div>
        </el-form-item>
        <el-form-item v-if="form.type === 'java'" label="云机安装位置">
          <span style="font-size: 12px; color: #606266">&lt;安装根&gt;\resources\game\minecraft\java\jdk-{{ form.javaMajor }}</span>
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="form.notes" type="textarea" :rows="2" />
        </el-form-item>
        <el-form-item v-if="uploading" label="进度">
          <el-progress :percentage="uploadPercent" />
          <div class="el-upload__tip">{{ uploadStatus }}</div>
        </el-form-item>
      </el-form>
      <span slot="footer">
        <el-button size="small" :disabled="uploading" @click="uploadVisible = false">取消</el-button>
        <el-button type="primary" size="small" :loading="uploading" :disabled="!uploading && scanningVersions" @click="startUpload">
          {{ isExternal ? (form.type === 'cloud' || form.type === 'java' ? '登记直链' : '登记外链') : (form.type === 'java' ? '上传 Java 运行时' : '开始上传') }}
        </el-button>
      </span>
    </el-dialog>

    <el-dialog :title="editForm.type === 'java' ? '编辑 Java 运行时' : '编辑客户端包'" :visible.sync="editVisible" width="520px">
      <el-form label-width="110px" size="small">
        <el-form-item label="类型">
          <el-tag :type="editForm.type === 'eagler' ? 'warning' : (editForm.type === 'java' ? 'danger' : 'success')" size="mini">
            {{ editForm.type === 'eagler' ? 'Eagler' : (editForm.type === 'java' ? 'Java 运行时' : '云游戏') }}
          </el-tag>
          <span class="el-upload__tip">类型不可修改</span>
        </el-form-item>
        <el-form-item v-if="editForm.type === 'java'" label="Java 主版本">
          <el-input-number v-model="editForm.javaMajor" :min="5" :max="100" />
          <div class="el-upload__tip">修改主版本后落盘位置变为 resources/game/minecraft/java/jdk-{{ editForm.javaMajor }}；下发安装时会重新校验目标目录。</div>
        </el-form-item>
        <el-form-item v-if="editForm.type === 'java'" label="sha256">
          <el-input v-model="editForm.sha256" placeholder="64 位十六进制；留空则不强制校验哈希" />
        </el-form-item>
        <el-form-item label="名称"><el-input v-model="editForm.name" /></el-form-item>
        <el-form-item label="版本"><el-input v-model="editForm.version" /></el-form-item>
        <el-form-item v-if="editForm.type === 'cloud'" label="解包目录" required>
          <el-input v-model="editForm.targetDir" placeholder="例如 1.12.2-Forge_14.23.5.2864（必填）" />
          <div class="el-upload__tip" style="line-height: 1.7; margin-top: 4px">
            必须与客户端 zip 内 <code>versions\&lt;目录名&gt;\&lt;目录名&gt;.json</code> 的目录名一致；
            云机按该目录启动客户端，填错会导致会话准备时报 409。只能包含字母、数字、点、下划线和短横线（1-64 位）。
          </div>
        </el-form-item>
        <el-form-item v-if="editForm.source === 'external'" label="直链地址">
          <el-input v-model="editForm.externalUrl" placeholder="换链接等于换制品，会重新探测并派生新版本号" />
        </el-form-item>
        <el-form-item v-if="editForm.type === 'cloud' && editForm.source === 'external'" label="发布源">
          <el-input v-model="editForm.feedUrl" placeholder="https://cdn.example.com/clients/latest.json" />
        </el-form-item>
        <el-form-item v-if="editForm.type === 'eagler'" label="入口文件">
          <el-input v-model="editForm.entryPath" :disabled="editForm.source === 'builtin'" placeholder="上传时自动识别" />
          <div class="el-upload__tip">入口文件只能指向该包内的 .html/.htm；重新上传会生成新制品。</div>
        </el-form-item>
        <el-form-item label="备注"><el-input v-model="editForm.notes" type="textarea" :rows="2" /></el-form-item>
      </el-form>
      <span slot="footer">
        <el-button size="small" @click="editVisible = false">取消</el-button>
        <el-button type="primary" size="small" :loading="saving" @click="saveEdit">保存</el-button>
      </span>
    </el-dialog>
  </div>
</template>

<script>
import {
  listClientPackages,
  updateClientPackage,
  setClientPackageEnabled,
  deleteClientPackage,
  initClientPackageUpload,
  uploadClientPackageChunk,
  finishClientPackageUpload,
  abortClientPackageUpload,
  registerExternalClientPackage,
  probeClientPackage,
  refreshClientPackageFeed
} from '@/api/erp'
import { scanZipVersionDirs } from '@/utils/zipVersions'

export default {
  name: 'WebGameClientCenterPackages',
  data() {
    return {
      loading: false,
      saving: false,
      rows: [],
      activeType: 'all',
      uploadVisible: false,
      editVisible: false,
      uploadFile: null,
      fileList: [],
      uploading: false,
      uploadPercent: 0,
      uploadStatus: '',
      uploadId: '',
      scanningVersions: false,
      versionCandidates: [],
      versionScanMessage: '',
      scanSeq: 0,
      lastAutoTargetDir: '',
      form: this.emptyForm(),
      editForm: {}
    }
  },
  computed: {
    displayRows() {
      if (this.activeType === 'all') return this.rows
      return this.rows.filter(r => r.type === this.activeType)
    },
    accept() {
      if (this.form.type === 'eagler') return '.html,.htm,.zip'
      return '.zip'
    },
    uploadTip() {
      if (this.form.type === 'java') {
        return 'JDK 的 .zip 包，顶层为 jdk-' + this.form.javaMajor + '/ 或单层目录，内含 release 与 bin/javaw.exe。'
      }
      return this.form.type === 'eagler'
        ? '支持单个 .html/.htm，或包含入口的 .zip；zip 会优先识别 index.html。'
        : '整份 .minecraft 的 .zip：根目录或唯一一层子目录含 versions/<版本目录>/<版本目录>.json（Forge 包还需 mods/）。'
    },
    isExternal() {
      if (this.form.type === 'java') return this.form.javaSource === 'link'
      if (this.form.type === 'cloud') return this.form.cloudSource === 'link'
      return this.form.eaglerSource === 'external'
    },
    showFilePicker() {
      if (this.form.type === 'java') return this.form.javaSource === 'file'
      if (this.form.type === 'cloud') return this.form.cloudSource === 'file'
      return this.form.eaglerSource === 'file'
    }
  },
  created() {
    this.getList()
  },
  methods: {
    emptyForm() {
      return {
        type: 'eagler',
        eaglerSource: 'file',
        cloudSource: 'file',
        javaSource: 'file',
        javaMajor: 21,
        sha256: '',
        name: '',
        version: '',
        targetDir: '',
        externalUrl: '',
        feedUrl: '',
        notes: ''
      }
    },
    getList() {
      this.loading = true
      listClientPackages().then(res => {
        const data = res.data || {}
        this.rows = data.rows || data.packages || []
      }).finally(() => {
        this.loading = false
      })
    },
    openUpload() {
      this.form = this.emptyForm()
      this.uploadFile = null
      this.fileList = []
      this.uploadPercent = 0
      this.uploadStatus = ''
      this.uploading = false
      this.resetVersionScan()
      this.uploadVisible = true
      this.$nextTick(() => { if (this.$refs.upload) this.$refs.upload.clearFiles() })
    },
    onTypeChange() {
      this.uploadFile = null
      this.fileList = []
      this.form.version = ''
      this.form.targetDir = ''
      this.resetVersionScan()
      this.$nextTick(() => { if (this.$refs.upload) this.$refs.upload.clearFiles() })
    },
    onCloudSourceChange() {
      this.uploadFile = null
      this.fileList = []
      this.form.version = ''
      this.form.targetDir = ''
      this.resetVersionScan()
      this.$nextTick(() => { if (this.$refs.upload) this.$refs.upload.clearFiles() })
    },
    onEaglerSourceChange() {
      this.uploadFile = null
      this.fileList = []
      this.resetVersionScan()
      this.$nextTick(() => { if (this.$refs.upload) this.$refs.upload.clearFiles() })
    },
    onFileChange(file, fileList) {
      this.uploadFile = file.raw
      this.fileList = fileList.slice(-1)
      if (!this.form.name) this.form.name = file.name.replace(/\.(zip|html?|htm)$/i, '')
      if (this.form.type === 'cloud' && this.form.cloudSource === 'file') {
        if (this.form.targetDir && this.form.targetDir === this.lastAutoTargetDir) {
          this.form.targetDir = ''
          this.lastAutoTargetDir = ''
        }
        this.scanCloudZipVersions(file.raw)
      }
    },
    onFileRemove() {
      this.uploadFile = null
      this.fileList = []
      this.resetVersionScan()
    },
    resetVersionScan() {
      this.scanSeq += 1
      this.scanningVersions = false
      this.versionCandidates = []
      this.versionScanMessage = ''
      this.lastAutoTargetDir = ''
    },
    scanCloudZipVersions(file) {
      const seq = ++this.scanSeq
      this.scanningVersions = true
      this.versionCandidates = []
      this.versionScanMessage = ''
      if (!file || !/\.zip$/i.test(file.name || '')) {
        this.scanningVersions = false
        this.versionScanMessage = '当前文件不是 .zip，无法自动识别版本目录，请手动输入解包目录。'
        return
      }
      scanZipVersionDirs(file).then(list => {
        if (seq !== this.scanSeq) return
        this.versionCandidates = list
        const current = (this.form.targetDir || '').trim()
        if (list.length === 1) {
          if (!current) {
            this.form.targetDir = list[0]
            this.lastAutoTargetDir = list[0]
            this.versionScanMessage = `已从压缩包识别到 versions/${list[0]}/，已自动填入解包目录；如与实际布局不同可手动修改。`
          } else if (current === list[0]) {
            this.versionScanMessage = `已确认解包目录与压缩包内 versions/${list[0]}/ 一致。`
          } else {
            this.versionScanMessage = `压缩包内只发现 versions/${list[0]}/，当前填写的「${current}」与它不一致，请核对或改为 ${list[0]}。`
          }
        } else if (list.length > 1) {
          this.versionScanMessage = `已从压缩包发现 ${list.length} 个 versions/ 下的版本目录（${list.join('、')}），请选择本次要启动的版本，或直接输入。`
        } else {
          this.versionScanMessage = '未在压缩包中发现 versions/<版本目录>/<版本目录>.json；请确认压缩包结构，或手动输入解包目录。'
        }
      }).catch(err => {
        if (seq !== this.scanSeq) return
        this.versionCandidates = []
        this.versionScanMessage = '自动扫描失败：' + ((err && err.message) || '无法读取 zip 中央目录') + '。请手动输入解包目录。'
      }).finally(() => {
        if (seq === this.scanSeq) this.scanningVersions = false
      })
    },
    queryTargetDirSuggestions(queryString, cb) {
      const q = (queryString || '').trim().toLowerCase()
      const items = this.versionCandidates
        .filter(v => !q || v.toLowerCase().includes(q))
        .map(v => ({ value: v }))
      cb(items)
    },
    validateTargetDirField(value) {
      const v = (value || '').trim()
      if (!v) return '解包目录为必填项，请选择或输入压缩包内 versions/ 下的版本目录'
      if (!/^[A-Za-z0-9._-]{1,64}$/.test(v)) {
        return '解包目录只能包含字母、数字、下划线、点、短横线（1-64 位）'
      }
      return ''
    },
    onUploadDialogClosed() {
      if (this.uploading && this.uploadId) {
        abortClientPackageUpload(this.uploadId)
      }
    },
    startUpload() {
      if (this.isExternal) {
        return this.submitExternal()
      }
      if (!this.uploadFile) {
        this.$message.warning(this.form.type === 'java' ? '请选择 JDK zip 文件' : '请选择客户端文件')
        return
      }
      if (this.form.type === 'cloud') {
        if (this.scanningVersions) {
          this.$message.warning('正在扫描压缩包版本目录，请稍候再上传')
          return
        }
        const targetErr = this.validateTargetDirField(this.form.targetDir)
        if (targetErr) {
          this.$message.warning(targetErr)
          return
        }
        this.form.targetDir = this.form.targetDir.trim()
        if (this.form.cloudSource === 'file' && this.versionCandidates.length &&
          !this.versionCandidates.includes(this.form.targetDir)) {
          this.$message.warning(`解包目录「${this.form.targetDir}」不在压缩包发现的版本目录中（${this.versionCandidates.join('、')}），请重新选择或输入`)
          return
        }
      }
      if (this.form.type === 'java') {
        if (!/\.zip$/i.test(this.uploadFile.name)) {
          this.$message.warning('Java 运行时只支持 .zip 压缩包')
          return
        }
        const jm = Number(this.form.javaMajor)
        if (!Number.isInteger(jm) || jm < 5 || jm > 100) {
          this.$message.warning('请填写有效的 Java 主版本（如 8 / 17 / 21 / 25）')
          return
        }
        this.form.javaMajor = jm
      }
      this.uploading = true
      this.uploadPercent = 0
      this.uploadStatus = '初始化…'
      const file = this.uploadFile
      initClientPackageUpload({
        type: this.form.type,
        fileName: file.name,
        size: file.size,
        name: this.form.name,
        version: this.form.version,
        javaMajor: this.form.type === 'java' ? Number(this.form.javaMajor) : undefined,
        targetDir: this.form.type === 'cloud' ? this.form.targetDir : ''
      }).then(res => {
        const data = res.data || {}
        if (!data.uploadId) throw new Error('没有拿到 uploadId')
        this.uploadId = data.uploadId
        const chunkSize = data.chunkSize || 512 * 1024
        const total = Math.ceil(file.size / chunkSize) || 1
        let index = 0
        const next = () => {
          if (index >= total) {
            this.uploadStatus = this.form.type === 'java' ? '合并并核验 JDK release 版本…' : '合并并校验…'
            return finishClientPackageUpload(this.uploadId).then(res2 => {
              this.uploadId = ''
              this.$message.success((res2 && res2.msg) || (this.form.type === 'java' ? 'Java 运行时包已上传并核验通过' : '客户端包已上传'))
              this.uploadVisible = false
              this.getList()
            })
          }
          const start = index * chunkSize
          const end = Math.min(file.size, start + chunkSize)
          return this.readBase64(file.slice(start, end)).then(b64 => {
            return uploadClientPackageChunk(this.uploadId, index, b64).then(() => {
              index++
              this.uploadPercent = Math.min(99, Math.floor(index * 100 / total))
              this.uploadStatus = `已上传 ${index}/${total} 块`
              return next()
            })
          })
        }
        return next()
      }).catch(err => {
        const msg = (err && err.message) || '上传失败'
        if (this.form.type === 'java') {
          this.$alert(msg, 'Java 运行时上传未通过', { type: 'error' }).catch(() => {})
        } else {
          this.$message.error(msg)
        }
        if (this.uploadId) abortClientPackageUpload(this.uploadId)
        this.uploadId = ''
      }).finally(() => {
        this.uploading = false
      })
    },
    submitExternal() {
      if (!this.form.externalUrl) {
        this.$message.warning(this.form.type === 'eagler' ? '请填写外链地址' : '请填写直链地址')
        return
      }
      if (this.form.type === 'cloud') {
        const targetErr = this.validateTargetDirField(this.form.targetDir)
        if (targetErr) {
          this.$message.warning(targetErr)
          return
        }
        this.form.targetDir = this.form.targetDir.trim()
      }
      if (this.form.type === 'java') {
        const jm = Number(this.form.javaMajor)
        if (!Number.isInteger(jm) || jm < 5 || jm > 100) {
          this.$message.warning('Java 运行时直链需填写有效的主版本号（如 8 / 17 / 21 / 25）')
          return
        }
        this.form.javaMajor = jm
      }
      if (!this.form.name) {
        if (this.form.type === 'java') {
          this.form.name = 'JDK ' + this.form.javaMajor + ' 运行时'
        } else {
          this.$message.warning('请填写名称（或留空，由链接末段自动生成）')
          return
        }
      }
      this.uploading = true
      registerExternalClientPackage({
        type: this.form.type,
        name: this.form.name,
        version: this.form.version,
        javaMajor: this.form.type === 'java' ? Number(this.form.javaMajor) : undefined,
        sha256: this.form.type === 'java' ? (this.form.sha256 || '') : undefined,
        targetDir: this.form.type === 'cloud' ? this.form.targetDir : '',
        externalUrl: this.form.externalUrl,
        feedUrl: this.form.type === 'cloud' ? this.form.feedUrl : '',
        notes: this.form.notes,
        enabled: true
      }).then(res => {
        const msg = (res && res.msg) || ''
        this.$message.success(msg || (this.form.type === 'eagler' ? '外链客户端已登记' : '直链已登记'))
        this.uploadVisible = false
        this.getList()
      }).catch(err => {
        if (this.form.type === 'java' && err && err.message) {
          this.$alert(err.message, '登记失败', { type: 'warning' }).catch(() => {})
        }
      }).finally(() => {
        this.uploading = false
      })
    },
    probeRow(row) {
      probeClientPackage(row.id).then(res => {
        const d = (res && res.data) || {}
        this.$message.success(`已探测：${this.formatSize(d.size)} / ${d.version || '无版本'}`)
        this.getList()
      })
    },
    checkFeed(row) {
      refreshClientPackageFeed(row.id).then(res => {
        this.$message.success((res && res.msg) || '已检查发布源')
        this.getList()
      })
    },
    formatSize(n) {
      const v = Number(n) || 0
      if (v >= 1024 * 1024) return (v / 1024 / 1024).toFixed(1) + ' MB'
      if (v >= 1024) return (v / 1024).toFixed(1) + ' KB'
      return v + ' B'
    },
    readBase64(blob) {
      return new Promise((resolve, reject) => {
        const reader = new FileReader()
        reader.onload = () => {
          const s = String(reader.result || '')
          resolve(s.substring(s.indexOf(',') + 1))
        }
        reader.onerror = reject
        reader.readAsDataURL(blob)
      })
    },
    toggleEnabled(row) {
      const enabled = !row.enabled
      setClientPackageEnabled(row.id, enabled).then(() => {
        this.$message.success(enabled ? '已启用' : '已停用')
        this.getList()
      })
    },
    remove(row) {
      this.$confirm(`删除客户端包「${row.name}」？文件会一起删除，已引用它的客户端会失效。`, '确认', { type: 'warning' }).then(() => {
        return deleteClientPackage(row.id)
      }).then(() => {
        this.$message.success('已删除')
        this.getList()
      }).catch(() => {})
    },
    openEdit(row) {
      this.editForm = {
        id: row.id,
        type: row.type,
        source: row.source,
        name: row.name,
        version: row.version,
        targetDir: row.targetDir,
        entryPath: row.entryPath,
        javaMajor: Number(row.javaMajor) || 21,
        sha256: row.sha256 || '',
        externalUrl: row.externalUrl || '',
        feedUrl: row.feedUrl || '',
        notes: row.notes || ''
      }
      this.editVisible = true
    },
    saveEdit() {
      if (this.editForm.type === 'cloud') {
        const targetErr = this.validateTargetDirField(this.editForm.targetDir)
        if (targetErr) {
          this.$message.warning(targetErr)
          return
        }
        this.editForm.targetDir = this.editForm.targetDir.trim()
      }
      this.saving = true
      const payload = {
        name: this.editForm.name,
        version: this.editForm.version,
        notes: this.editForm.notes
      }
      if (this.editForm.type === 'cloud') payload.targetDir = this.editForm.targetDir
      if (this.editForm.type === 'java') {
        payload.javaMajor = Number(this.editForm.javaMajor)
        payload.sha256 = this.editForm.sha256 || ''
      }
      if (this.editForm.type === 'eagler' && this.editForm.source !== 'builtin') {
        payload.entryPath = this.editForm.entryPath
      }
      if (this.editForm.source === 'external') {
        payload.externalUrl = this.editForm.externalUrl
        if (this.editForm.type === 'cloud') payload.feedUrl = this.editForm.feedUrl
      }
      updateClientPackage(this.editForm.id, payload).then(() => {
        this.$message.success('已保存')
        this.editVisible = false
        this.getList()
      }).finally(() => {
        this.saving = false
      })
    },
    openExternal(row) {
      if (row.externalUrl) window.open(row.externalUrl, '_blank')
    }
  }
}
</script>
