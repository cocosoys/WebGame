/**
 * 从 zip 中央目录扫描 Minecraft 客户端可用的版本目录名。
 *
 * <p>只读取 zip 尾部 EOCD 与中央目录，不解压文件，适合 200MB~1GB 的客户端整包。
 * 支持两种客户端布局：
 *   - 根目录布局：versions/&lt;版本&gt;/&lt;版本&gt;.json
 *   - 单层包装目录：&lt;wrapper&gt;/versions/&lt;版本&gt;/&lt;版本&gt;.json
 * 与 cloud-session-agent 的 InstallClientZip 接受范围一致。</p>
 */

const EOCD_SIG = 0x06054b50
const ZIP64_LOCATOR_SIG = 0x07064b50
const ZIP64_EOCD_SIG = 0x06064b50
const CENTRAL_SIG = 0x02014b50
const MAX_CENTRAL_DIR = 64 * 1024 * 1024

function readU64(dv, offset) {
  const lo = dv.getUint32(offset, true)
  const hi = dv.getUint32(offset + 4, true)
  return hi * 4294967296 + lo
}

function readSlice(blob, start, end) {
  const part = blob.slice(start, end)
  if (part && typeof part.arrayBuffer === 'function') {
    return part.arrayBuffer()
  }
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => resolve(reader.result)
    reader.onerror = () => reject(reader.error || new Error('读取 zip 失败'))
    reader.readAsArrayBuffer(part)
  })
}

function collectVersionDir(path, out) {
  if (!path || path.endsWith('/')) return
  const parts = path.replace(/\\/g, '/').split('/').filter(Boolean)
  if (parts.some(p => p === '__MACOSX')) return
  let version = ''
  let fileName = ''
  if (parts.length === 3 && parts[0] === 'versions') {
    version = parts[1]
    fileName = parts[2]
  } else if (parts.length === 4 && parts[1] === 'versions') {
    version = parts[2]
    fileName = parts[3]
  } else {
    return
  }
  if (!/^[A-Za-z0-9._-]{1,64}$/.test(version)) return
  if (fileName === version + '.json') out.add(version)
}

/**
 * @param {File|Blob} file 浏览器选择的 zip 文件
 * @returns {Promise<string[]>} 排序后的版本目录名；不是有效 zip 时抛错
 */
export async function scanZipVersionDirs(file) {
  if (!file || !file.size) return []
  const tailLen = Math.min(file.size, 65557 + 20)
  const tailStart = file.size - tailLen
  const tailBuf = await readSlice(file, tailStart, file.size)
  const tail = new DataView(tailBuf)

  let eocd = -1
  for (let i = tail.byteLength - 22; i >= 0; i--) {
    if (tail.getUint32(i, true) === EOCD_SIG) {
      const commentLen = tail.getUint16(i + 20, true)
      if (i + 22 + commentLen <= tail.byteLength) {
        eocd = i
        break
      }
    }
  }
  if (eocd < 0) {
    throw new Error('不是有效的 zip 文件（找不到中央目录结尾）')
  }

  let totalEntries = tail.getUint16(eocd + 10, true)
  let cdSize = tail.getUint32(eocd + 12, true)
  let cdOffset = tail.getUint32(eocd + 16, true)

  if (totalEntries === 0xffff || cdSize === 0xffffffff || cdOffset === 0xffffffff) {
    if (eocd >= 20 && tail.getUint32(eocd - 20, true) === ZIP64_LOCATOR_SIG) {
      const z64Offset = readU64(tail, eocd - 20 + 8)
      if (z64Offset >= 0 && z64Offset + 56 <= file.size) {
        const z64Buf = await readSlice(file, z64Offset, z64Offset + 56)
        const z64 = new DataView(z64Buf)
        if (z64.getUint32(0, true) === ZIP64_EOCD_SIG) {
          totalEntries = readU64(z64, 32)
          cdSize = readU64(z64, 40)
          cdOffset = readU64(z64, 48)
        }
      }
    }
  }

  if (cdSize <= 0 || cdSize > MAX_CENTRAL_DIR) {
    throw new Error('zip 中央目录大小异常，无法自动扫描')
  }
  if (cdOffset < 0 || cdOffset + cdSize > file.size) {
    throw new Error('zip 中央目录偏移异常，无法自动扫描')
  }

  const cdBuf = await readSlice(file, cdOffset, cdOffset + cdSize)
  const cdBytes = new Uint8Array(cdBuf)
  const cd = new DataView(cdBuf)
  const decoder = new TextDecoder('utf-8')
  const found = new Set()
  let pos = 0
  for (let n = 0; n < totalEntries && pos + 46 <= cdBytes.byteLength; n++) {
    if (cd.getUint32(pos, true) !== CENTRAL_SIG) break
    const nameLen = cd.getUint16(pos + 28, true)
    const extraLen = cd.getUint16(pos + 30, true)
    const commentLen = cd.getUint16(pos + 32, true)
    const nameStart = pos + 46
    if (nameStart + nameLen > cdBytes.byteLength) break
    const name = decoder.decode(cdBytes.subarray(nameStart, nameStart + nameLen))
    collectVersionDir(name, found)
    pos = nameStart + nameLen + extraLen + commentLen
  }
  return Array.from(found).sort((a, b) => a.localeCompare(b))
}