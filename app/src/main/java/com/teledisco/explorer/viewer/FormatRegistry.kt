package com.teledisco.explorer.viewer

import android.webkit.MimeTypeMap
import com.teledisco.explorer.index.Node
import java.io.File
import java.io.RandomAccessFile

enum class ViewerKind(val label: String) {
    IMAGE("Imagem"),
    VIDEO("Vídeo"),
    AUDIO("Áudio"),
    PDF("PDF"),
    DOCUMENT("Documento"),
    SPREADSHEET("Planilha"),
    PRESENTATION("Apresentação"),
    CODE_TEXT("Texto / Código"),
    ARCHIVE("Compactado"),
    MODEL_3D("Modelo 3D"),
    EXTERNAL_ONLY("Binário / App externo"),
}

data class FormatSpec(
    val ext: String,
    val mime: String,
    val label: String,
    val kind: ViewerKind,
    val openMethod: String,
    val viewerName: String,
    val convertibleTo: List<String> = emptyList(),
    val limitations: String = "Nenhuma limitação relevante.",
)

object FormatRegistry {

    val allSpecs: List<FormatSpec> = listOf(
        // Imagens
        FormatSpec("jpg", "image/jpeg", "Imagem JPEG", ViewerKind.IMAGE, "Download sob demanda + cache local", "Visualizador de Imagem (zoom/EXIF/slides)", listOf("png", "webp", "pdf"), "Até 40 MB no visualizador em tela cheia; maiores via Baixar."),
        FormatSpec("jpeg", "image/jpeg", "Imagem JPEG", ViewerKind.IMAGE, "Download sob demanda + cache local", "Visualizador de Imagem (zoom/EXIF/slides)", listOf("png", "webp", "pdf"), "Até 40 MB no visualizador em tela cheia; maiores via Baixar."),
        FormatSpec("png", "image/png", "Imagem PNG", ViewerKind.IMAGE, "Download sob demanda + cache local", "Visualizador de Imagem (zoom/EXIF/slides)", listOf("jpg", "webp", "pdf"), "Transparência preservada; ao converter para JPG usa fundo escuro/branco."),
        FormatSpec("webp", "image/webp", "Imagem WebP", ViewerKind.IMAGE, "Download sob demanda + cache local", "Visualizador de Imagem (zoom/EXIF/slides)", listOf("png", "jpg", "pdf"), "Animações WebP exibem o quadro principal."),
        FormatSpec("bmp", "image/bmp", "Imagem Bitmap", ViewerKind.IMAGE, "Download sob demanda + cache local", "Visualizador de Imagem (zoom/slides)", listOf("png", "jpg", "webp", "pdf"), "Sem EXIF."),
        FormatSpec("gif", "image/gif", "Imagem GIF", ViewerKind.IMAGE, "Download sob demanda + cache local", "Visualizador de Imagem", listOf("png", "jpg"), "Exibe quadro estático no bitmap; use Abrir com para GIFs complexos."),
        FormatSpec("heic", "image/heic", "Imagem HEIC", ViewerKind.IMAGE, "Download sob demanda + cache local", "Visualizador de Imagem (Android 10+)", listOf("jpg", "png", "pdf"), "Depende do decoder HEIC do aparelho."),
        FormatSpec("heif", "image/heif", "Imagem HEIF", ViewerKind.IMAGE, "Download sob demanda + cache local", "Visualizador de Imagem (Android 10+)", listOf("jpg", "png", "pdf"), "Depende do decoder HEIF do aparelho."),
        FormatSpec("svg", "image/svg+xml", "Gráfico Vetorial SVG", ViewerKind.DOCUMENT, "Download cache + WebView estático seguro", "Visualizador Seguro HTML/SVG + Código", listOf("txt"), "Scripts JS embutidos permanecem bloqueados por segurança."),

        // Vídeos
        FormatSpec("mp4", "video/mp4", "Vídeo MP4", ViewerKind.VIDEO, "Streaming progressivo TDLib (TdDataSource)", "Player Media3 ExoPlayer (faixas/legendas/velocidade)", emptyList(), "Arquivos divididos em múltiplas partes exigem baixar."),
        FormatSpec("mkv", "video/x-matroska", "Vídeo Matroska (MKV)", ViewerKind.VIDEO, "Streaming progressivo TDLib (TdDataSource)", "Player Media3 ExoPlayer (faixas/legendas/velocidade)", emptyList(), "Codecs proprietários dependem do suporte de mídia do Android."),
        FormatSpec("webm", "video/webm", "Vídeo WebM", ViewerKind.VIDEO, "Streaming progressivo TDLib (TdDataSource)", "Player Media3 ExoPlayer (faixas/legendas/velocidade)", emptyList(), "Requer parte única para streaming."),
        FormatSpec("mov", "video/quicktime", "Vídeo QuickTime (MOV)", ViewerKind.VIDEO, "Streaming progressivo TDLib (TdDataSource)", "Player Media3 ExoPlayer (faixas/legendas/velocidade)", emptyList(), "Depende dos codecs H.264/HEVC/AAC do aparelho."),
        FormatSpec("3gp", "video/3gpp", "Vídeo 3GP", ViewerKind.VIDEO, "Streaming progressivo TDLib", "Player Media3 ExoPlayer", emptyList(), "Codecs antigos podem variar por dispositivo."),
        FormatSpec("avi", "video/x-msvideo", "Vídeo AVI", ViewerKind.VIDEO, "Streaming / Cache + fallback externo", "Player Media3 ExoPlayer / App externo", emptyList(), "Contêiner AVI nem sempre possui extractor nativo no Media3; use Abrir com se necessário."),

        // Áudios
        FormatSpec("mp3", "audio/mpeg", "Áudio MP3", ViewerKind.AUDIO, "Streaming progressivo / Cache local", "Player de Áudio Media3 ExoPlayer", emptyList(), "Posição salva automaticamente."),
        FormatSpec("m4a", "audio/mp4", "Áudio M4A / AAC", ViewerKind.AUDIO, "Streaming progressivo / Cache local", "Player de Áudio Media3 ExoPlayer", emptyList(), "Posição salva automaticamente."),
        FormatSpec("ogg", "audio/ogg", "Áudio OGG", ViewerKind.AUDIO, "Streaming progressivo / Cache local", "Player de Áudio Media3 ExoPlayer", emptyList(), "Posição salva automaticamente."),
        FormatSpec("opus", "audio/opus", "Áudio Opus", ViewerKind.AUDIO, "Streaming progressivo / Cache local", "Player de Áudio Media3 ExoPlayer", emptyList(), "Posição salva automaticamente."),
        FormatSpec("wav", "audio/wav", "Áudio WAV", ViewerKind.AUDIO, "Streaming progressivo / Cache local", "Player de Áudio Media3 ExoPlayer", emptyList(), "Arquivos WAV gigantes consome mais rede em streaming."),
        FormatSpec("flac", "audio/flac", "Áudio FLAC", ViewerKind.AUDIO, "Streaming progressivo / Cache local", "Player de Áudio Media3 ExoPlayer", emptyList(), "Sem perda; posição salva automaticamente."),
        FormatSpec("aac", "audio/aac", "Áudio AAC", ViewerKind.AUDIO, "Streaming progressivo / Cache local", "Player de Áudio Media3 ExoPlayer", emptyList(), "Suportado via ADTS/Media3."),

        // PDF
        FormatSpec("pdf", "application/pdf", "Documento PDF", ViewerKind.PDF, "Download cache local", "Leitor de PDF Nativo (PdfRenderer + busca PdfBox)", listOf("png"), "PDFs digitalizados sem camada OCR não possuem texto pesquisável; conversão PNG limitada às primeiras 30 páginas."),

        // Documentos & Ebooks
        FormatSpec("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "Documento Word (DOCX)", ViewerKind.DOCUMENT, "Download cache + XML streaming", "Leitor OOXML Nativo (parágrafos/títulos/tabelas)", listOf("txt", "pdf"), "Macros, equações complexas e layout avançado são exibidos como texto estruturado."),
        FormatSpec("odt", "application/vnd.oasis.opendocument.text", "Documento OpenDocument (ODT)", ViewerKind.DOCUMENT, "Download cache + XML streaming", "Leitor ODF Nativo", listOf("txt", "pdf"), "Imagens embutidas são omitidas na leitura estruturada."),
        FormatSpec("epub", "application/epub+zip", "Livro Digital EPUB", ViewerKind.DOCUMENT, "Download cache + capítulos ZIP/XHTML", "Leitor de Capítulos EPUB", listOf("txt"), "Livros com DRM não podem ser abertos."),
        FormatSpec("rtf", "application/rtf", "Documento Rich Text (RTF)", ViewerKind.DOCUMENT, "Download cache + parser RTF", "Leitor de Texto RTF", listOf("txt", "pdf"), "Formatação avançada convertida em texto limpo."),
        FormatSpec("md", "text/markdown", "Documento Markdown", ViewerKind.DOCUMENT, "Download cache", "Leitor Markdown / Editor de Código", listOf("html", "pdf", "txt"), "Diagramas remotos não carregam offline."),
        FormatSpec("html", "text/html", "Página HTML", ViewerKind.DOCUMENT, "Download cache + WebView isolado", "Visualizador Seguro HTML (JS desativado) + Fonte", listOf("txt"), "JavaScript e acesso a arquivos locais permanecem desativados por segurança."),
        FormatSpec("htm", "text/html", "Página HTML", ViewerKind.DOCUMENT, "Download cache + WebView isolado", "Visualizador Seguro HTML (JS desativado) + Fonte", listOf("txt"), "JavaScript desativado por segurança."),

        // Planilhas
        FormatSpec("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "Planilha Excel (XLSX)", ViewerKind.SPREADSHEET, "Download cache + parser OOXML por abas", "Visualizador de Planilhas (grade/abas/busca)", listOf("csv"), "Fórmulas exibem o último valor calculado salvo; limite de 5.000 linhas por aba na prévia."),
        FormatSpec("ods", "application/vnd.oasis.opendocument.spreadsheet", "Planilha OpenDocument (ODS)", ViewerKind.SPREADSHEET, "Download cache + parser ODF", "Visualizador de Planilhas (grade/abas/busca)", listOf("csv"), "Limite de 5.000 linhas por aba na prévia."),
        FormatSpec("csv", "text/csv", "Tabela CSV", ViewerKind.SPREADSHEET, "Download cache + leitura em streaming", "Visualizador Tabular CSV + Editor", listOf("tsv", "json", "txt"), "Máximo de 10.000 linhas carregadas por vez."),
        FormatSpec("tsv", "text/tab-separated-values", "Tabela TSV", ViewerKind.SPREADSHEET, "Download cache + leitura em streaming", "Visualizador Tabular TSV + Editor", listOf("csv", "json", "txt"), "Máximo de 10.000 linhas carregadas por vez."),

        // Apresentações
        FormatSpec("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation", "Apresentação PowerPoint (PPTX)", ViewerKind.PRESENTATION, "Download cache + XML por slide", "Visualizador de Slides e Notas", listOf("txt"), "Transições animadas e formas vetoriais são convertidas em cards de texto."),
        FormatSpec("odp", "application/vnd.oasis.opendocument.presentation", "Apresentação OpenDocument (ODP)", ViewerKind.PRESENTATION, "Download cache + XML por slide", "Visualizador de Slides", listOf("txt"), "Layout exibido em cartões de leitura por slide."),

        // Texto & Código
        FormatSpec("txt", "text/plain", "Texto Simples", ViewerKind.CODE_TEXT, "Download cache paginado (blocos de 1 MB)", "Visualizador / Editor de Cópia Local", listOf("pdf", "md"), "Edição cria nova cópia local; nunca altera o original no Telegram."),
        FormatSpec("log", "text/plain", "Arquivo de Log", ViewerKind.CODE_TEXT, "Download cache paginado", "Visualizador / Editor de Cópia Local", listOf("txt"), "Arquivos grandes carregados em janelas paginadas."),
        FormatSpec("json", "application/json", "Dados JSON", ViewerKind.CODE_TEXT, "Download cache paginado", "Editor de Código com Destaque de Sintaxe", listOf("csv", "txt"), "Conversão para CSV disponível para listas de objetos."),
        FormatSpec("xml", "application/xml", "Documento XML", ViewerKind.CODE_TEXT, "Download cache paginado", "Editor de Código com Destaque de Sintaxe", listOf("txt"), "Sintaxe destacada."),
        FormatSpec("kt", "text/x-kotlin", "Código Kotlin", ViewerKind.CODE_TEXT, "Download cache paginado", "Editor de Código com Destaque de Sintaxe", listOf("txt", "pdf"), "Somente leitura/cópia; não executa código."),
        FormatSpec("java", "text/x-java-source", "Código Java", ViewerKind.CODE_TEXT, "Download cache paginado", "Editor de Código com Destaque de Sintaxe", listOf("txt", "pdf"), "Não executa código."),
        FormatSpec("py", "text/x-python", "Script Python", ViewerKind.CODE_TEXT, "Download cache paginado", "Editor de Código com Destaque de Sintaxe", listOf("txt", "pdf"), "Não executa scripts por segurança."),
        FormatSpec("js", "application/javascript", "Código JavaScript", ViewerKind.CODE_TEXT, "Download cache paginado", "Editor de Código com Destaque de Sintaxe", listOf("txt"), "Não executa scripts."),
        FormatSpec("ts", "application/typescript", "Código TypeScript", ViewerKind.CODE_TEXT, "Download cache paginado", "Editor de Código com Destaque de Sintaxe", listOf("txt"), "Não executa scripts."),
        FormatSpec("sql", "application/sql", "Script SQL", ViewerKind.CODE_TEXT, "Download cache paginado", "Editor de Código com Destaque de Sintaxe", listOf("txt"), "Destaque SQL; não executa consultas."),
        FormatSpec("yaml", "text/yaml", "Configuração YAML", ViewerKind.CODE_TEXT, "Download cache paginado", "Editor de Código com Destaque de Sintaxe", listOf("txt"), "Destaque YAML."),
        FormatSpec("yml", "text/yaml", "Configuração YML", ViewerKind.CODE_TEXT, "Download cache paginado", "Editor de Código com Destaque de Sintaxe", listOf("txt"), "Destaque YAML."),
        FormatSpec("ini", "text/plain", "Configuração INI/CFG/VDF", ViewerKind.CODE_TEXT, "Download cache paginado", "Editor de Texto e Sintaxe", listOf("txt"), "Inclui .cfg, .conf, .vdf, .toml, .properties."),
        FormatSpec("c", "text/x-csrc", "Código C/C++/C#/Go/Rust", ViewerKind.CODE_TEXT, "Download cache paginado", "Editor de Código com Destaque de Sintaxe", listOf("txt"), "Suporta também .cpp, .h, .cs, .go, .rs, .php, .rb, .sh, .bat, .ps1, .lua, .tcl, .css."),

        // Arquivos compactados
        FormatSpec("zip", "application/zip", "Arquivo ZIP", ViewerKind.ARCHIVE, "Download cache + leitura segura ZipFile", "Explorador de Compactados (abre itens internos)", emptyList(), "Proteção contra path traversal e limite de 50 MB por arquivo extraído na prévia."),
        FormatSpec("7z", "application/x-7z-compressed", "Arquivo 7-Zip", ViewerKind.ARCHIVE, "Download cache + Commons Compress SevenZFile", "Explorador de Compactados (abre itens internos)", emptyList(), "Arquivos 7Z criptografados exigem app externo ou download."),
        FormatSpec("rar", "application/vnd.rar", "Arquivo RAR", ViewerKind.ARCHIVE, "Download cache + Junrar", "Explorador de Compactados", emptyList(), "Suporta formato RAR v4; arquivos RAR5 ou criptografados exigem app externo."),
        FormatSpec("tar", "application/x-tar", "Arquivo TAR", ViewerKind.ARCHIVE, "Download cache + TarArchiveInputStream", "Explorador de Compactados", emptyList(), "Leitura direta sem extrair todo o pacote."),
        FormatSpec("tgz", "application/gzip", "Arquivo TAR.GZ / TGZ", ViewerKind.ARCHIVE, "Download cache + Gzip + TarArchiveInputStream", "Explorador de Compactados", emptyList(), "Também detecta extensões .tar.gz, .tar.bz2, .tar.xz."),
        FormatSpec("gz", "application/gzip", "Arquivo GZIP", ViewerKind.ARCHIVE, "Download cache + GzipCompressor", "Explorador de Compactados", emptyList(), "Extrai conteúdo único interno ou lista TAR embutido."),
        FormatSpec("bz2", "application/x-bzip2", "Arquivo BZIP2", ViewerKind.ARCHIVE, "Download cache + BZip2Compressor", "Explorador de Compactados", emptyList(), "Extrai fluxo único ou TAR."),
        FormatSpec("xz", "application/x-xz", "Arquivo XZ", ViewerKind.ARCHIVE, "Download cache + XZCompressor", "Explorador de Compactados", emptyList(), "Extrai fluxo único ou TAR."),
        FormatSpec("apk", "application/vnd.android.package-archive", "Pacote Android (APK)", ViewerKind.ARCHIVE, "Download cache + inspeção ZIP segura", "Explorador ZIP do Pacote + Instalação via Android", emptyList(), "Nunca instala automaticamente; permite inspecionar arquivos internos ou enviar para o instalador do sistema."),
        FormatSpec("jar", "application/java-archive", "Pacote Java (JAR)", ViewerKind.ARCHIVE, "Download cache + ZipFile", "Explorador de Compactados", emptyList(), "Leitura segura apenas."),

        // Modelos 3D
        FormatSpec("obj", "model/obj", "Modelo 3D Wavefront OBJ", ViewerKind.MODEL_3D, "Download cache + parser vetorial", "Visualizador 3D OpenGL ES (órbita/zoom/wireframe)", emptyList(), "Sem carregamento de texturas MTL externas; até 450 mil triângulos."),
        FormatSpec("stl", "model/stl", "Modelo 3D STL", ViewerKind.MODEL_3D, "Download cache + STL ASCII/Binário", "Visualizador 3D OpenGL ES (órbita/zoom/wireframe)", emptyList(), "Suporta STL ASCII e Binário; até 450 mil triângulos."),
        FormatSpec("ply", "model/ply", "Modelo 3D PLY", ViewerKind.MODEL_3D, "Download cache + parser ASCII PLY", "Visualizador 3D OpenGL ES (órbita/zoom/wireframe)", emptyList(), "Suporta variantes PLY ASCII; PLY binário comprimido limitado."),
        FormatSpec("glb", "model/gltf-binary", "Modelo 3D GLB (glTF Binário)", ViewerKind.MODEL_3D, "Download cache + parser glTF 2.0 BIN", "Visualizador 3D OpenGL ES (geometria)", emptyList(), "Renderiza malhas glTF padrão não-Draco (sem texturas PBR/animações esqueléticas)."),

        // Legados / Binários externos
        FormatSpec("doc", "application/msword", "Documento Word Legado (.doc)", ViewerKind.EXTERNAL_ONLY, "Download cache + Abrir com app externo", "Abertura Externa / Inspeção de Metadados", emptyList(), "Formato binário OLE2 legado sem renderizador nativo embutido; requer aplicativo externo."),
        FormatSpec("xls", "application/vnd.ms-excel", "Planilha Excel Legada (.xls)", ViewerKind.EXTERNAL_ONLY, "Download cache + Abrir com app externo", "Abertura Externa / Inspeção de Metadados", emptyList(), "Formato binário OLE2 legado; requer aplicativo externo."),
        FormatSpec("ppt", "application/vnd.ms-powerpoint", "Apresentação Legada (.ppt)", ViewerKind.EXTERNAL_ONLY, "Download cache + Abrir com app externo", "Abertura Externa / Inspeção de Metadados", emptyList(), "Formato binário OLE2 legado; requer aplicativo externo."),
        FormatSpec("exe", "application/octet-stream", "Executável Windows (.exe)", ViewerKind.EXTERNAL_ONLY, "Bloqueado para execução; inspeção hex/cabeçalho", "Inspetor Seguro de Cabeçalho", emptyList(), "Nunca executado por segurança."),
    )

    private val codeExtensions = setOf(
        "txt", "log", "json", "xml", "yaml", "yml", "ini", "cfg", "conf", "vdf", "properties", "toml", "info", "config",
        "kt", "kts", "java", "py", "js", "jsx", "ts", "tsx", "c", "cpp", "cc", "h", "hpp", "cs", "go", "rs",
        "php", "rb", "sh", "bat", "ps1", "sql", "css", "scss", "tcl", "lua", "gradle", "env", "gitignore", "dockerfile",
    )

    fun extOf(fileName: String): String {
        val lower = fileName.lowercase()
        return when {
            lower.endsWith(".tar.gz") -> "tgz"
            lower.endsWith(".tar.bz2") -> "tbz2"
            lower.endsWith(".tar.xz") -> "txz"
            else -> lower.substringAfterLast('.', "")
        }
    }

    fun identify(node: Node): FormatSpec = identifyByName(node.name)

    fun identifyByName(fileName: String, localFile: File? = null): FormatSpec {
        val ext = extOf(fileName)
        val spec = allSpecs.firstOrNull { it.ext == ext }
        if (spec != null) {
            if (localFile != null && localFile.exists()) {
                val magic = detectMagicMime(localFile)
                if (magic != null && magic.first != spec.kind && ext !in setOf("docx", "xlsx", "pptx", "odt", "ods", "odp", "epub", "apk", "jar")) {
                    // Verifica assinatura real se extensão e bytes não baterem (ex.: PNG renomeado para .bin)
                    return FormatSpec(ext, magic.second, "${spec.label} (assinatura: ${magic.third})", magic.first, spec.openMethod, spec.viewerName, spec.convertibleTo, spec.limitations)
                }
            }
            return spec
        }

        if (ext in codeExtensions || fileName.equals("README", true) || fileName.equals("LICENSE", true) || fileName.equals("Makefile", true)) {
            return FormatSpec(
                ext = ext.ifEmpty { "txt" },
                mime = "text/plain",
                label = "Código / Texto (${ext.uppercase().ifEmpty { "TXT" }})",
                kind = ViewerKind.CODE_TEXT,
                openMethod = "Download cache paginado",
                viewerName = "Editor de Código com Destaque de Sintaxe",
                convertibleTo = listOf("txt", "pdf"),
                limitations = "Edição gera cópia local; nunca altera o original.",
            )
        }

        if (ext == "tbz2") return allSpecs.first { it.ext == "bz2" }.copy(ext = "tbz2", label = "Arquivo TAR.BZ2")
        if (ext == "txz") return allSpecs.first { it.ext == "xz" }.copy(ext = "txz", label = "Arquivo TAR.XZ")
        if (ext == "tar.gz") return allSpecs.first { it.ext == "tgz" }

        val sysMime = runCatching { MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) }.getOrNull()
        if (localFile != null && localFile.exists()) {
            val magic = detectMagicMime(localFile)
            if (magic != null) {
                return FormatSpec(
                    ext = ext,
                    mime = magic.second,
                    label = magic.third,
                    kind = magic.first,
                    openMethod = "Detecção automática por conteúdo",
                    viewerName = "Visualizador ${magic.first.label}",
                )
            }
        }

        val kind = when {
            sysMime?.startsWith("image/") == true -> ViewerKind.IMAGE
            sysMime?.startsWith("video/") == true -> ViewerKind.VIDEO
            sysMime?.startsWith("audio/") == true -> ViewerKind.AUDIO
            sysMime?.startsWith("text/") == true -> ViewerKind.CODE_TEXT
            else -> ViewerKind.EXTERNAL_ONLY
        }
        return FormatSpec(
            ext = ext,
            mime = sysMime ?: "application/octet-stream",
            label = if (ext.isNotBlank()) "Arquivo ${ext.uppercase()}" else "Arquivo binário",
            kind = kind,
            openMethod = if (kind == ViewerKind.EXTERNAL_ONLY) "Inspeção segura + App externo" else "MIME do sistema + Cache",
            viewerName = if (kind == ViewerKind.EXTERNAL_ONLY) "Cartão Técnico / App Externo" else "Visualizador ${kind.label}",
            limitations = if (kind == ViewerKind.EXTERNAL_ONLY) "Sem visualizador interno dedicado; permite inspecionar cabeçalho hexadecimal ou abrir externamente." else "Nenhuma limitação conhecida.",
        )
    }

    /** Lê apenas os primeiros bytes (magic bytes) para confirmar o formato real sem carregar arquivo inteiro. */
    fun detectMagicMime(file: File): Triple<ViewerKind, String, String>? = runCatching {
        if (!file.exists() || file.length() == 0L) return null
        val buf = ByteArray(512)
        val n = RandomAccessFile(file, "r").use { it.read(buf) }
        if (n < 4) return null

        fun startsWith(vararg bytes: Int): Boolean =
            n >= bytes.size && bytes.indices.all { i -> (buf[i].toInt() and 0xFF) == bytes[i] }

        when {
            startsWith(0x25, 0x50, 0x44, 0x46) -> Triple(ViewerKind.PDF, "application/pdf", "PDF (%PDF)")
            startsWith(0x89, 0x50, 0x4E, 0x47) -> Triple(ViewerKind.IMAGE, "image/png", "PNG")
            startsWith(0xFF, 0xD8, 0xFF) -> Triple(ViewerKind.IMAGE, "image/jpeg", "JPEG")
            startsWith(0x47, 0x49, 0x46, 0x38) -> Triple(ViewerKind.IMAGE, "image/gif", "GIF")
            startsWith(0x42, 0x4D) -> Triple(ViewerKind.IMAGE, "image/bmp", "BMP")
            startsWith(0x52, 0x49, 0x46, 0x46) && n >= 12 -> {
                val sub = String(buf, 8, 4, Charsets.US_ASCII)
                when (sub) {
                    "WEBP" -> Triple(ViewerKind.IMAGE, "image/webp", "WebP")
                    "WAVE" -> Triple(ViewerKind.AUDIO, "audio/wav", "WAV")
                    "AVI " -> Triple(ViewerKind.VIDEO, "video/x-msvideo", "AVI")
                    else -> null
                }
            }
            startsWith(0x50, 0x4B, 0x03, 0x04) || startsWith(0x50, 0x4B, 0x05, 0x06) ->
                Triple(ViewerKind.ARCHIVE, "application/zip", "ZIP / Contêiner OOXML")
            startsWith(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) ->
                Triple(ViewerKind.ARCHIVE, "application/x-7z-compressed", "7-Zip")
            startsWith(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07) ->
                Triple(ViewerKind.ARCHIVE, "application/vnd.rar", "RAR")
            startsWith(0x1F, 0x8B) ->
                Triple(ViewerKind.ARCHIVE, "application/gzip", "GZIP")
            startsWith(0x42, 0x5A, 0x68) ->
                Triple(ViewerKind.ARCHIVE, "application/x-bzip2", "BZIP2")
            startsWith(0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00) ->
                Triple(ViewerKind.ARCHIVE, "application/x-xz", "XZ")
            startsWith(0x67, 0x6C, 0x54, 0x46) ->
                Triple(ViewerKind.MODEL_3D, "model/gltf-binary", "GLB (glTF 2.0)")
            startsWith(0x4F, 0x67, 0x67, 0x53) ->
                Triple(ViewerKind.AUDIO, "audio/ogg", "OGG")
            startsWith(0x66, 0x4C, 0x61, 0x43) ->
                Triple(ViewerKind.AUDIO, "audio/flac", "FLAC")
            startsWith(0x49, 0x44, 0x33) ->
                Triple(ViewerKind.AUDIO, "audio/mpeg", "MP3 (ID3)")
            n >= 265 && String(buf, 257, 5, Charsets.US_ASCII) == "ustar" ->
                Triple(ViewerKind.ARCHIVE, "application/x-tar", "TAR")
            isLikelyUtf8Text(buf, n) ->
                Triple(ViewerKind.CODE_TEXT, "text/plain", "Texto UTF-8")
            else -> null
        }
    }.getOrNull()

    private fun isLikelyUtf8Text(buf: ByteArray, len: Int): Boolean {
        var control = 0
        for (i in 0 until len) {
            val b = buf[i].toInt() and 0xFF
            if (b == 0) return false
            if (b < 0x20 && b != 0x09 && b != 0x0A && b != 0x0D) control++
        }
        return control * 20 <= len
    }
}
