package com.teledisco.explorer.viewer

import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.teledisco.explorer.ui.TdPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

data class Mesh3D(
    val positions: FloatArray,
    val normals: FloatArray,
    val triangleCount: Int,
    val vertexCount: Int,
)

private const val MAX_3D_TRIANGLES = 450_000

@Composable
fun Model3dViewerScreen(
    file: File,
    ext: String,
    modifier: Modifier = Modifier,
) {
    var mesh by remember(file.absolutePath) { mutableStateOf<Mesh3D?>(null) }
    var parseError by remember(file.absolutePath) { mutableStateOf<String?>(null) }
    var wireframe by remember { mutableStateOf(false) }
    var autoRotate by remember { mutableStateOf(true) }
    var rotX by remember { mutableFloatStateOf(20f) }
    var rotY by remember { mutableFloatStateOf(30f) }
    var zoom by remember { mutableFloatStateOf(1.0f) }

    LaunchedEffect(file.absolutePath, ext) {
        val res = withContext(Dispatchers.IO) {
            runCatching { loadMesh3D(file, ext) }
        }
        res.fold(
            onSuccess = { m ->
                if (m.triangleCount == 0) parseError = "Arquivo 3D sem triângulos renderizáveis."
                else mesh = m
            },
            onFailure = { e -> parseError = "Erro ao ler modelo 3D: ${e.message}" },
        )
    }

    Column(modifier.fillMaxSize().background(Color(0xFF0E1720))) {
        Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val statsTxt = mesh?.let { "${it.triangleCount} triângulos · ${it.vertexCount} vértices" } ?: "Carregando 3D…"
                Text(statsTxt, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                IconButton({ wireframe = !wireframe }) {
                    Icon(Icons.Filled.GridOn, "Wireframe", tint = if (wireframe) TdPalette.AccentBlue else MaterialTheme.colorScheme.onSurface)
                }
                IconButton({ autoRotate = !autoRotate }) {
                    Icon(Icons.Filled.Autorenew, "Auto-rotação", tint = if (autoRotate) TdPalette.AccentBlue else MaterialTheme.colorScheme.onSurface)
                }
                IconButton({ rotX = 20f; rotY = 30f; zoom = 1.0f }) {
                    Icon(Icons.Filled.Refresh, "Centralizar câmera")
                }
            }
        }

        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoomChange, _ ->
                        autoRotate = false
                        rotY += pan.x * 0.4f
                        rotX = (rotX + pan.y * 0.4f).coerceIn(-89f, 89f)
                        zoom = (zoom * zoomChange).coerceIn(0.35f, 4.5f)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val m = mesh
            when {
                parseError != null -> Text(parseError!!, color = Color(0xFFEAEFF4), modifier = Modifier.padding(24.dp))
                m != null -> AndroidView(
                    factory = { ctx ->
                        GLSurfaceView(ctx).apply {
                            setEGLContextClientVersion(2)
                            val r = MeshGlRenderer(m)
                            tag = r
                            setRenderer(r)
                            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                        }
                    },
                    update = { view ->
                        val r = view.tag as? MeshGlRenderer ?: return@AndroidView
                        r.wireframe = wireframe
                        r.autoRotate = autoRotate
                        r.rotX = rotX
                        r.rotY = rotY
                        r.zoom = zoom
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

private class MeshGlRenderer(private val mesh: Mesh3D) : GLSurfaceView.Renderer {
    @Volatile var wireframe = false
    @Volatile var autoRotate = true
    @Volatile var rotX = 20f
    @Volatile var rotY = 30f
    @Volatile var zoom = 1f

    private var program = 0
    private var spinAngle = 0f
    private val posBuf: FloatBuffer = ByteBuffer.allocateDirect(mesh.positions.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(mesh.positions); position(0)
    }
    private val normBuf: FloatBuffer = ByteBuffer.allocateDirect(mesh.normals.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(mesh.normals); position(0)
    }

    private val proj = FloatArray(16)
    private val view = FloatArray(16)
    private val model = FloatArray(16)
    private val mvp = FloatArray(16)
    private val mv = FloatArray(16)

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.055f, 0.09f, 0.125f, 1f)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)

        val vsh = """
            uniform mat4 uMvp;
            uniform mat4 uMv;
            attribute vec3 aPos;
            attribute vec3 aNorm;
            varying vec3 vNorm;
            void main() {
                vNorm = normalize((uMv * vec4(aNorm, 0.0)).xyz);
                gl_Position = uMvp * vec4(aPos, 1.0);
            }
        """.trimIndent()
        val fsh = """
            precision mediump float;
            varying vec3 vNorm;
            uniform vec3 uColor;
            void main() {
                vec3 light = normalize(vec3(0.45, 0.7, 0.8));
                float diff = max(abs(dot(normalize(vNorm), light)), 0.15);
                vec3 col = uColor * (0.32 + 0.75 * diff);
                gl_FragColor = vec4(col, 1.0);
            }
        """.trimIndent()

        fun compile(type: Int, src: String): Int {
            val id = GLES20.glCreateShader(type)
            GLES20.glShaderSource(id, src)
            GLES20.glCompileShader(id)
            return id
        }
        val vs = compile(GLES20.GL_VERTEX_SHADER, vsh)
        val fs = compile(GLES20.GL_FRAGMENT_SHADER, fsh)
        program = GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, vs)
            GLES20.glAttachShader(it, fs)
            GLES20.glLinkProgram(it)
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        val aspect = width.toFloat() / height.coerceAtLeast(1).toFloat()
        Matrix.perspectiveM(proj, 0, 45f, aspect, 0.05f, 50f)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        if (autoRotate) spinAngle = (spinAngle + 0.5f) % 360f

        Matrix.setLookAtM(view, 0, 0f, 0f, 2.8f / zoom.coerceIn(0.3f, 5f), 0f, 0f, 0f, 0f, 1f, 0f)
        Matrix.setIdentityM(model, 0)
        Matrix.rotateM(model, 0, rotX, 1f, 0f, 0f)
        Matrix.rotateM(model, 0, rotY + (if (autoRotate) spinAngle else 0f), 0f, 1f, 0f)
        Matrix.multiplyMM(mv, 0, view, 0, model, 0)
        Matrix.multiplyMM(mvp, 0, proj, 0, mv, 0)

        GLES20.glUseProgram(program)
        val posLoc = GLES20.glGetAttribLocation(program, "aPos")
        val normLoc = GLES20.glGetAttribLocation(program, "aNorm")
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 3, GLES20.GL_FLOAT, false, 0, posBuf)
        GLES20.glEnableVertexAttribArray(normLoc)
        GLES20.glVertexAttribPointer(normLoc, 3, GLES20.GL_FLOAT, false, 0, normBuf)

        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uMvp"), 1, false, mvp, 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uMv"), 1, false, mv, 0)
        GLES20.glUniform3f(GLES20.glGetUniformLocation(program, "uColor"), 0.36f, 0.64f, 0.90f)

        val mode = if (wireframe) GLES20.GL_LINES else GLES20.GL_TRIANGLES
        GLES20.glDrawArrays(mode, 0, mesh.triangleCount * 3)
        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDisableVertexAttribArray(normLoc)
    }
}

fun loadMesh3D(file: File, ext: String): Mesh3D {
    val rawTris = when (ext.lowercase()) {
        "stl" -> parseStl(file)
        "obj" -> parseObj(file)
        "ply" -> parsePlyAscii(file)
        "glb" -> parseGlb(file)
        else -> throw IllegalArgumentException("Formato 3D não suportado: .$ext")
    }
    return normalizeAndBuildMesh(rawTris)
}

private fun normalizeAndBuildMesh(tris: FloatArray): Mesh3D {
    if (tris.isEmpty()) return Mesh3D(FloatArray(0), FloatArray(0), 0, 0)
    var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var minZ = Float.MAX_VALUE
    var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
    var i = 0
    while (i + 2 < tris.size) {
        val x = tris[i]; val y = tris[i + 1]; val z = tris[i + 2]
        if (x < minX) minX = x; if (x > maxX) maxX = x
        if (y < minY) minY = y; if (y > maxY) maxY = y
        if (z < minZ) minZ = z; if (z > maxZ) maxZ = z
        i += 3
    }
    val cx = (minX + maxX) * 0.5f
    val cy = (minY + maxY) * 0.5f
    val cz = (minZ + maxZ) * 0.5f
    val span = max(maxX - minX, max(maxY - minY, maxZ - minZ)).coerceAtLeast(1e-6f)
    val scale = 1.6f / span

    val triCount = tris.size / 9
    val norm = FloatArray(tris.size)
    for (t in 0 until triCount) {
        val b = t * 9
        for (k in 0..2) {
            tris[b + k * 3] = (tris[b + k * 3] - cx) * scale
            tris[b + k * 3 + 1] = (tris[b + k * 3 + 1] - cy) * scale
            tris[b + k * 3 + 2] = (tris[b + k * 3 + 2] - cz) * scale
        }
        val ux = tris[b + 3] - tris[b]; val uy = tris[b + 4] - tris[b + 1]; val uz = tris[b + 5] - tris[b + 2]
        val vx = tris[b + 6] - tris[b]; val vy = tris[b + 7] - tris[b + 1]; val vz = tris[b + 8] - tris[b + 2]
        var nx = uy * vz - uz * vy
        var ny = uz * vx - ux * vz
        var nz = ux * vy - uy * vx
        val len = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-6f)
        nx /= len; ny /= len; nz /= len
        for (k in 0..2) {
            norm[b + k * 3] = nx
            norm[b + k * 3 + 1] = ny
            norm[b + k * 3 + 2] = nz
        }
    }
    return Mesh3D(tris, norm, triCount, triCount * 3)
}

private fun parseStl(file: File): FloatArray {
    val head = ByteArray(256)
    val n = FileInputStream(file).use { it.read(head) }
    val headStr = if (n > 0) String(head, 0, n, Charsets.US_ASCII) else ""
    if (headStr.trimStart().startsWith("solid") && headStr.contains("facet", ignoreCase = true)) {
        val floats = ArrayList<Float>(4096)
        file.bufferedReader(Charsets.UTF_8).use { r ->
            var line = r.readLine()
            while (line != null && floats.size / 9 < MAX_3D_TRIANGLES) {
                val t = line.trim()
                if (t.startsWith("vertex ")) {
                    val p = t.split(Regex("\\s+"))
                    if (p.size >= 4) {
                        floats += p[1].toFloatOrNull() ?: 0f
                        floats += p[2].toFloatOrNull() ?: 0f
                        floats += p[3].toFloatOrNull() ?: 0f
                    }
                }
                line = r.readLine()
            }
        }
        val rem = floats.size % 9
        return floats.take(floats.size - rem).toFloatArray()
    }
    // Binary STL
    DataInputStream(BufferedInputStream(FileInputStream(file))).use { dis ->
        val header = ByteArray(80)
        dis.readFully(header)
        val countBytes = ByteArray(4)
        dis.readFully(countBytes)
        val count = ByteBuffer.wrap(countBytes).order(ByteOrder.LITTLE_ENDIAN).int.coerceIn(0, MAX_3D_TRIANGLES)
        val out = FloatArray(count * 9)
        val rec = ByteArray(50)
        for (i in 0 until count) {
            if (dis.read(rec) < 50) break
            val bb = ByteBuffer.wrap(rec).order(ByteOrder.LITTLE_ENDIAN)
            bb.position(12) // pula normal
            for (k in 0 until 9) out[i * 9 + k] = bb.float
        }
        return out
    }
}

private fun parseObj(file: File): FloatArray {
    val verts = ArrayList<Float>(4096)
    val tris = ArrayList<Float>(8192)
    file.bufferedReader(Charsets.UTF_8).use { r ->
        var line = r.readLine()
        while (line != null && tris.size / 9 < MAX_3D_TRIANGLES) {
            val t = line.trim()
            if (t.startsWith("v ")) {
                val p = t.split(Regex("\\s+"))
                if (p.size >= 4) {
                    verts += p[1].toFloatOrNull() ?: 0f
                    verts += p[2].toFloatOrNull() ?: 0f
                    verts += p[3].toFloatOrNull() ?: 0f
                }
            } else if (t.startsWith("f ")) {
                val p = t.split(Regex("\\s+")).drop(1)
                val indices = p.mapNotNull { tok ->
                    val raw = tok.substringBefore('/').toIntOrNull() ?: return@mapNotNull null
                    if (raw > 0) raw - 1 else (verts.size / 3) + raw
                }
                for (k in 1 until indices.lastIndex) {
                    val triIdx = intArrayOf(indices[0], indices[k], indices[k + 1])
                    if (triIdx.all { it >= 0 && it * 3 + 2 < verts.size }) {
                        for (idx in triIdx) {
                            tris += verts[idx * 3]
                            tris += verts[idx * 3 + 1]
                            tris += verts[idx * 3 + 2]
                        }
                    }
                }
            }
            line = r.readLine()
        }
    }
    return tris.toFloatArray()
}

private fun parsePlyAscii(file: File): FloatArray {
    var vertCount = 0
    var faceCount = 0
    val verts = ArrayList<Float>()
    val tris = ArrayList<Float>()
    file.bufferedReader(Charsets.UTF_8).use { r ->
        var inHeader = true
        var line = r.readLine()
        while (line != null) {
            val t = line.trim()
            if (inHeader) {
                if (t.startsWith("format ") && !t.contains("ascii")) {
                    throw IllegalArgumentException("Somente PLY ASCII é suportado no momento.")
                }
                if (t.startsWith("element vertex ")) vertCount = t.removePrefix("element vertex ").toIntOrNull() ?: 0
                if (t.startsWith("element face ")) faceCount = t.removePrefix("element face ").toIntOrNull() ?: 0
                if (t == "end_header") inHeader = false
            } else if (verts.size / 3 < vertCount) {
                val p = t.split(Regex("\\s+"))
                if (p.size >= 3) {
                    verts += p[0].toFloatOrNull() ?: 0f
                    verts += p[1].toFloatOrNull() ?: 0f
                    verts += p[2].toFloatOrNull() ?: 0f
                }
            } else if (faceCount > 0 && tris.size / 9 < MAX_3D_TRIANGLES) {
                val p = t.split(Regex("\\s+"))
                val n = p.firstOrNull()?.toIntOrNull() ?: 0
                if (n >= 3 && p.size >= n + 1) {
                    val idx = (1..n).mapNotNull { p[it].toIntOrNull() }
                    for (k in 1 until idx.lastIndex) {
                        val tIdx = intArrayOf(idx[0], idx[k], idx[k + 1])
                        if (tIdx.all { it >= 0 && it * 3 + 2 < verts.size }) {
                            for (v in tIdx) {
                                tris += verts[v * 3]; tris += verts[v * 3 + 1]; tris += verts[v * 3 + 2]
                            }
                        }
                    }
                }
                faceCount--
            }
            line = r.readLine()
        }
    }
    return tris.toFloatArray()
}

private fun parseGlb(file: File): FloatArray {
    DataInputStream(BufferedInputStream(FileInputStream(file))).use { dis ->
        val header = ByteArray(12)
        dis.readFully(header)
        val hb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val magic = hb.int
        if (magic != 0x46546C67) throw IllegalArgumentException("Cabeçalho GLB inválido.")
        val jsonHdr = ByteArray(8)
        dis.readFully(jsonHdr)
        val jLen = ByteBuffer.wrap(jsonHdr).order(ByteOrder.LITTLE_ENDIAN).int.coerceIn(0, 8_000_000)
        val jsonBytes = ByteArray(jLen)
        dis.readFully(jsonBytes)
        val json = JSONObject(String(jsonBytes, Charsets.UTF_8))

        val binHdr = ByteArray(8)
        if (dis.read(binHdr) < 8) return FloatArray(0)
        val bLen = ByteBuffer.wrap(binHdr).order(ByteOrder.LITTLE_ENDIAN).int.coerceIn(0, 64_000_000)
        val bin = ByteArray(bLen)
        dis.readFully(bin)

        val accessors = json.optJSONArray("accessors") ?: return FloatArray(0)
        val views = json.optJSONArray("bufferViews") ?: return FloatArray(0)
        val meshes = json.optJSONArray("meshes") ?: return FloatArray(0)
        val tris = ArrayList<Float>()

        for (mi in 0 until meshes.length()) {
            val prims = meshes.getJSONObject(mi).optJSONArray("primitives") ?: continue
            for (pi in 0 until prims.length()) {
                val prim = prims.getJSONObject(pi)
                val posAccIdx = prim.optJSONObject("attributes")?.optInt("POSITION", -1) ?: -1
                if (posAccIdx < 0) continue
                val posAcc = accessors.getJSONObject(posAccIdx)
                val posView = views.getJSONObject(posAcc.getInt("bufferView"))
                val posOffset = posView.optInt("byteOffset", 0) + posAcc.optInt("byteOffset", 0)
                val posStride = posView.optInt("byteStride", 12).coerceAtLeast(12)
                val vCount = posAcc.getInt("count")

                fun readPos(vIdx: Int): Triple<Float, Float, Float> {
                    val off = posOffset + vIdx * posStride
                    val bb = ByteBuffer.wrap(bin, off, 12).order(ByteOrder.LITTLE_ENDIAN)
                    return Triple(bb.float, bb.float, bb.float)
                }

                val idxAccIdx = prim.optInt("indices", -1)
                if (idxAccIdx >= 0) {
                    val iAcc = accessors.getJSONObject(idxAccIdx)
                    val iView = views.getJSONObject(iAcc.getInt("bufferView"))
                    val iOffset = iView.optInt("byteOffset", 0) + iAcc.optInt("byteOffset", 0)
                    val iCount = iAcc.getInt("count")
                    val compType = iAcc.getInt("componentType") // 5123=USHORT, 5125=UINT, 5121=UBYTE
                    val bb = ByteBuffer.wrap(bin, iOffset, (bin.size - iOffset).coerceAtLeast(0)).order(ByteOrder.LITTLE_ENDIAN)
                    var t = 0
                    while (t + 2 < iCount && tris.size / 9 < MAX_3D_TRIANGLES) {
                        fun nextIdx(): Int = when (compType) {
                            5121 -> bb.get().toInt() and 0xFF
                            5123 -> bb.short.toInt() and 0xFFFF
                            else -> bb.int
                        }
                        val a = nextIdx(); val b = nextIdx(); val c = nextIdx()
                        for (v in intArrayOf(a, b, c)) {
                            if (v in 0 until vCount) {
                                val (x, y, z) = readPos(v)
                                tris += x; tris += y; tris += z
                            }
                        }
                        t += 3
                    }
                } else {
                    var v = 0
                    while (v + 2 < vCount && tris.size / 9 < MAX_3D_TRIANGLES) {
                        for (k in 0..2) {
                            val (x, y, z) = readPos(v + k)
                            tris += x; tris += y; tris += z
                        }
                        v += 3
                    }
                }
            }
        }
        return tris.toFloatArray()
    }
}
