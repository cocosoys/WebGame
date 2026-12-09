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
        <el-button type="success" icon="el-icon-upload2" size="mini" @click="openUpload">上传客户端</el-button>
      </el-col>
      <el-col :span="6">
        <el-radio-group v-model="activeType" size="mini">
          <el-radio-button label="all">全部</el-radio-button>
          <el-radio-button label="eagler">Eagler</el-radio-button>
          <el-radio-button label="cloud">云游戏</el-radio-button>
        </el-radio-group>
      </el-col>
    </el-row>

    <el-table v-loading="loading" :data="displayRows" size="small">
      <el-table-column label="类型" align="center" width="110">
        <template slot-scope="scope">
          <el-tag :type="scope.row.type === 'eagler' ? 'warning' : 'success'" size="mini">
            {{ scope.row.type === 'eagler' ? 'Eagler' : '云游戏' }}
          </el-tag>
          <el-tag v-if="scope.row.link" type="primary" size="mini" style="margin-left: 4px">直链</el-tag>
          <el-tag v-else-if="scope.row.source === 'external'" type="info" size="mini" style="margin-left: 4px">外链</el-tag>
          <el-tag v-else-if="scope.row.source === 'builtin'" type="info" size="mini" style="margin-left: 4px">内置</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="名称" align="center" prop="name" min-width="150" show-overflow-tooltip />
      <el-table-column label="版本" align="center" prop="version" min-width="130" show-overflow-tooltip />
      <el-table-column label="大小" align="center" width="130">
        <template slot-scope="scope">
          {{ formatSize(scope.row.size) }}
          <!-- #126: 超过网关安全水位（200 MB）的云游戏包，自动下发会 502，提示手动投放 -->
          <el-tooltip
            v-if="scope.row.type === 'cloud' && Number(scope.row.size || 0) > 200 * 1024 * 1024"
            content="大包：经网关自动下发易 502（网关整包读进内存 OOM）。建议把解压目录直接拷到云机的 games\clients\<解包目录>（精确路径见「云游戏设备 → 下发更新」弹窗）。"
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
      title="上传客户端"
      :visible.sync="uploadVisible"
      width="580px"
      :close-on-click-modal="false"
      @closed="onUploadDialogClosed"
    >
      <el-form label-width="110px" size="small">
        <el-form-item label="客户端类型">
          <el-radio-group v-model="form.type" :disabled="uploading" @change="onTypeChange">
            <el-radio-button label="eagler">Eagler 客户端</el-radio-button>
            <el-radio-button label="cloud">云游戏客户端</el-radio-button>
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

        <el-form-item v-if="showFilePicker" label="客户端文件">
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

        <el-form-item v-if="isExternal" label="直链地址">
          <el-input
            v-model="form.externalUrl"
            :placeholder="form.type === 'cloud' ? 'https://cdn.example.com/minecraft-client.zip' : 'https://example.com/eagler/index.html'"
          />
          <div class="el-upload__tip">只填一个链接即可：名称、版本号、大小都会自动取；sha256 首次下载后自动回填。</div>
        </el-form-item>

        <el-form-item v-if="form.type === 'cloud' && form.cloudSource === 'link'" label="发布源（可选）">
          <el-input v-model="form.feedUrl" placeholder="https://cdn.example.com/clients/latest.json" />
          <div class="el-upload__tip">填了以后按 latest.json 自动发现新版本；留空则只按直链内容派生版本号。</div>
        </el-form-item>

        <el-form-item label="名称">
          <el-input v-model="form.name" placeholder="例如 1.12.2 整合包 / 1.8.9 Eagler" />
        </el-form-item>
        <el-form-item label="版本">
          <el-input v-model="form.version" placeholder="留空 = 由上游内容自动派生（直链推荐留空）" />
        </el-form-item>
        <el-form-item v-if="form.type === 'cloud'" label="解包目录">
          <el-input v-model="form.targetDir" placeholder="例如 1.12.2-Forge_14.23.5.2864" />
          <div class="el-upload__tip">首次下载后按 zip 实际布局校正；填错也能用。</div>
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
        <el-button type="primary" size="small" :loading="uploading" @click="startUpload">
          {{ isExternal ? (form.type === 'cloud' ? '登记直链' : '登记外链') : '开始上传' }}
        </el-button>
      </span>
    </el-dialog>

    <el-dialog title="编辑客户端包" :visible.sync="editVisible" width="520px">
      <el-form label-width="110px" size="small">
        <el-form-item label="类型">
          <el-tag :type="editForm.type === 'eagler' ? 'warning' : 'success'" size="mini">
            {{ editForm.type === 'eagler' ? 'Eagler' : '云游戏' }}
          </el-tag>
          <span class="el-upload__tip">类型不可修改</span>
        </el-form-item>
        <el-form-item label="名称"><el-input v-model="editForm.name" /></el-form-item>
        <el-form-item label="版本"><el-input v-model="editForm.version" /></el-form-item>
        <el-form-item v-if="editForm.type === 'cloud'" label="解包目录">
          <el-input v-model="editForm.targetDir" />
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

const DEFAULT_TARGET = '1.12.2-Forge_14.23.5.2864'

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
      return this.form.type === 'eagler' ? '.html,.htm,.zip' : '.zip'
    },
    uploadTip() {
      return this.form.type === 'eagler'
        ? '支持单个 .html/.htm，或包含入口的 .zip；zip 会优先识别 index.html。'
        : '整份 .minecraft 的 .zip，根目录或唯一一层子目录含 mods/ 或 versions/。'
    },
    isExternal() {
      if (this.form.type === 'cloud') return this.form.cloudSource === 'link'
      return this.form.eaglerSource === 'external'
    },
    showFilePicker() {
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
        name: '',
        version: '',
        targetDir: DEFAULT_TARGET,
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
      this.uploadVisible = true
      this.$nextTick(() => { if (this.$refs.upload) this.$refs.upload.clearFiles() })
    },
    onTypeChange() {
      this.uploadFile = null
      this.fileList = []
      if (this.form.type === 'cloud') {
        this.form.eaglerSource = 'file'
        this.form.version = this.form.version || DEFAULT_TARGET
        this.form.targetDir = this.form.targetDir || DEFAULT_TARGET
      }
      this.$nextTick(() => { if (this.$refs.upload) this.$refs.upload.clearFiles() })
    },
    onCloudSourceChange() {
      this.uploadFile = null
      this.fileList = []
      if (this.form.cloudSource === 'link') {
        // 直链的版本号由上游 Last-Modified/大小派生，留空让服务端自己算
        this.form.version = ''
      } else {
        this.form.version = this.form.version || DEFAULT_TARGET
      }
      this.$nextTick(() => { if (this.$refs.upload) this.$refs.upload.clearFiles() })
    },
    onEaglerSourceChange() {
      this.uploadFile = null
      this.fileList = []
      this.$nextTick(() => { if (this.$refs.upload) this.$refs.upload.clearFiles() })
    },
    onFileChange(file, fileList) {
      this.uploadFile = file.raw
      this.fileList = fileList.slice(-1)
      if (!this.form.name) this.form.name = file.name.replace(/\.(zip|html?|htm)$/i, '')
    },
    onFileRemove() {
      this.uploadFile = null
      this.fileList = []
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
        this.$message.warning('请选择客户端文件')
        return
      }
      if (this.form.type === 'cloud' && !this.form.targetDir) {
        this.$message.warning('解包目录不能为空')
        return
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
            this.uploadStatus = '合并并校验…'
            return finishClientPackageUpload(this.uploadId).then(() => {
              this.uploadId = ''
              this.$message.success('客户端包已上传')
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
        this.$message.error((err && err.message) || '上传失败')
        if (this.uploadId) abortClientPackageUpload(this.uploadId)
      }).finally(() => {
        this.uploading = false
      })
    },
    submitExternal() {
      if (!this.form.externalUrl) {
        this.$message.warning(this.form.type === 'cloud' ? '请填写直链地址' : '请填写外链地址')
        return
      }
      if (!this.form.name) {
        // 名称可以留空：服务端会用 URL 末段兜底，这里只是提醒
        this.$message.warning('请填写名称（或留空，由链接末段自动生成）')
        return
      }
      this.uploading = true
      registerExternalClientPackage({
        type: this.form.type,
        name: this.form.name,
        version: this.form.version,
        targetDir: this.form.type === 'cloud' ? this.form.targetDir : '',
        externalUrl: this.form.externalUrl,
        feedUrl: this.form.type === 'cloud' ? this.form.feedUrl : '',
        notes: this.form.notes,
        enabled: true
      }).then(res => {
        const msg = (res && res.msg) || ''
        this.$message.success(msg || (this.form.type === 'cloud' ? '直链客户端已登记' : '外链客户端已登记'))
        this.uploadVisible = false
        this.getList()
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
        externalUrl: row.externalUrl || '',
        feedUrl: row.feedUrl || '',
        notes: row.notes || ''
      }
      this.editVisible = true
    },
    saveEdit() {
      this.saving = true
      const payload = {
        name: this.editForm.name,
        version: this.editForm.version,
        notes: this.editForm.notes
      }
      if (this.editForm.type === 'cloud') payload.targetDir = this.editForm.targetDir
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
