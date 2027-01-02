package app.gamenative.utils

import android.content.Context
import app.gamenative.data.GameSource
import app.gamenative.filedetect.Detection
import java.io.ByteArrayOutputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.kotlin.mock

class LocalGameSignalDetectorTest {

    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun readImportedDlls_parsesPe32AndPe32PlusImportTables() {
        val pe64 = buildSyntheticPeWithImports(
            machine = PeVersionReader.MACHINE_AMD64,
            dllNames = listOf("KERNEL32.dll", "D3D12.DLL", "d3d12core.dll"),
        )
        assertEquals(
            setOf("kernel32.dll", "d3d12.dll", "d3d12core.dll"),
            PeVersionReader.readImportedDlls(pe64),
        )

        val pe32 = buildSyntheticPeWithImports(
            machine = PeVersionReader.MACHINE_I386,
            dllNames = listOf("D3D9.DLL", "DDRAW.dll"),
        )
        val file = temporary.newFile("legacy.exe").apply { writeBytes(pe32) }
        assertEquals(
            setOf("d3d9.dll", "ddraw.dll"),
            PeVersionReader.readImportedDlls(file),
        )
    }

    @Test
    fun readImportedDlls_handlesInvalidAndTruncatedInputsGracefully() {
        assertTrue(PeVersionReader.readImportedDlls(ByteArray(0)).isEmpty())
        assertTrue(PeVersionReader.readImportedDlls("not a pe".toByteArray()).isEmpty())
        val valid = buildSyntheticPeWithImports(PeVersionReader.MACHINE_AMD64, listOf("d3d11.dll"))
        assertTrue(PeVersionReader.readImportedDlls(valid.copyOf(0x60)).isEmpty())
        assertTrue(PeVersionReader.readImportedDlls(SyntheticPe.build(PeVersionReader.MACHINE_AMD64)).isEmpty())
    }

    @Test
    fun detectFromPathsAndImports_infersDirectXPriorityAndNormalizesDetection() {
        val dx12ViaImport = LocalGameSignalDetector.detectFromPathsAndImports(
            gameSource = GameSource.STEAM,
            relativePaths = listOf("Bin/d3d9.dll"),
            importedDlls = setOf("D3D12.DLL", "d3d11.dll"),
            detection = Detection(
                engines = listOf("Engine.Unreal"),
                sdks = listOf("SDK.NVIDIA_PhysX"),
                antiCheat = listOf("AntiCheat.EasyAntiCheat"),
            ),
            redistComponents = setOf("VCRUN2022"),
        )
        assertEquals(12, dx12ViaImport.directXMajor)
        assertEquals(setOf("unreal"), dx12ViaImport.engines)
        assertEquals(setOf("nvidia_physx"), dx12ViaImport.sdks)
        assertEquals(setOf("easyanticheat"), dx12ViaImport.antiCheats)
        assertEquals(setOf("vcrun2022"), dx12ViaImport.redistComponents)

        val dx12ViaDirectStorage = LocalGameSignalDetector.detectFromPathsAndImports(
            gameSource = GameSource.GOG,
            relativePaths = listOf("dstorage.dll"),
        )
        assertEquals(12, dx12ViaDirectStorage.directXMajor)

        val dx11 = LocalGameSignalDetector.detectFromPathsAndImports(
            gameSource = GameSource.EPIC,
            relativePaths = listOf("Engine/Binaries/d3d11.dll", "ddraw.dll"),
        )
        assertEquals(11, dx11.directXMajor)

        val dx9 = LocalGameSignalDetector.detectFromPathsAndImports(
            gameSource = GameSource.CUSTOM_GAME,
            relativePaths = listOf("d3dx9_43.dll", "d3d8.dll"),
        )
        assertEquals(9, dx9.directXMajor)

        val dx8Only = LocalGameSignalDetector.detectFromPathsAndImports(
            gameSource = GameSource.CUSTOM_GAME,
            relativePaths = listOf("ddraw.dll"),
        )
        assertEquals(8, dx8Only.directXMajor)

        val unknown = LocalGameSignalDetector.detectFromPathsAndImports(
            gameSource = GameSource.STEAM,
            relativePaths = listOf("data/game.pak"),
        )
        assertNull(unknown.directXMajor)
    }

    @Test
    fun detect_scansTempGameDirForPeImportsAndCommonRedist() {
        val gameDir = temporary.newFolder("sample_game")
        val exeBytes = buildSyntheticPeWithImports(
            machine = PeVersionReader.MACHINE_AMD64,
            dllNames = listOf("KERNEL32.dll", "d3d12.dll"),
        )
        File(gameDir, "Game.exe").writeBytes(exeBytes)
        val vcDir = File(gameDir, "_CommonRedist/vcredist/2022").apply { mkdirs() }
        File(vcDir, "VC_redist.x64.exe").writeBytes(byteArrayOf(0x4D, 0x5A))
        val dxDir = File(gameDir, "_CommonRedist/DirectX").apply { mkdirs() }
        File(dxDir, "DXSETUP.exe").writeBytes(byteArrayOf(0x4D, 0x5A))

        val context: Context = mock()
        val signals = LocalGameSignalDetector.detect(
            context = context,
            gameDir = gameDir,
            gameSource = GameSource.CUSTOM_GAME,
            executablePath = "Game.exe",
        )

        assertEquals(GameSource.CUSTOM_GAME, signals.gameSource)
        assertEquals(12, signals.directXMajor)
        assertEquals(64, signals.exeBitness)
        assertTrue("vcrun2022" in signals.redistComponents)
        assertTrue("direct3d" in signals.redistComponents)
        assertTrue("xaudio" in signals.redistComponents)
    }

    private fun buildSyntheticPeWithImports(machine: Int, dllNames: List<String>): ByteArray {
        val pe32Plus = machine == PeVersionReader.MACHINE_AMD64 || machine == PeVersionReader.MACHINE_ARM64
        val sectionRva = 0x1000
        val sectionFileOffset = 0x200

        val descriptorTableSize = (dllNames.size + 1) * IMPORT_DESCRIPTOR_BYTES
        val nameOffsets = IntArray(dllNames.size)
        val namesOut = ByteArrayOutputStream()
        for (i in dllNames.indices) {
            nameOffsets[i] = descriptorTableSize + namesOut.size()
            namesOut.write(dllNames[i].toByteArray(Charsets.US_ASCII))
            namesOut.write(0)
        }

        val section = ByteArrayOutputStream()
        for (i in dllNames.indices) {
            writeImportDescriptor(section, nameRva = sectionRva + nameOffsets[i])
        }
        writeImportDescriptor(section, nameRva = 0)
        section.write(namesOut.toByteArray())
        val sectionBytes = section.toByteArray()

        val optionalSize = if (pe32Plus) 240 else 224
        val directories = if (pe32Plus) 112 else 96
        val optional = ByteArray(optionalSize)
        le16(if (pe32Plus) 0x20B else 0x10B).copyInto(optional, 0)
        le32(16).copyInto(optional, directories - 4)
        val importDirectoryOffset = directories + IMPORT_DIRECTORY_INDEX * 8
        le32(sectionRva).copyInto(optional, importDirectoryOffset)
        le32(descriptorTableSize).copyInto(optional, importDirectoryOffset + 4)

        val sectionHeader = ByteArray(40)
        ".idata".toByteArray(Charsets.US_ASCII).copyInto(sectionHeader, 0)
        le32(sectionBytes.size).copyInto(sectionHeader, 8)
        le32(sectionRva).copyInto(sectionHeader, 12)
        le32(sectionBytes.size).copyInto(sectionHeader, 16)
        le32(sectionFileOffset).copyInto(sectionHeader, 20)

        val dos = ByteArray(0x40)
        dos[0] = 'M'.code.toByte()
        dos[1] = 'Z'.code.toByte()
        le32(0x40).copyInto(dos, 0x3C)

        val coff = ByteArray(24)
        "PE".toByteArray(Charsets.US_ASCII).copyInto(coff, 0)
        le16(machine).copyInto(coff, 4)
        le16(1).copyInto(coff, 6)
        le16(optionalSize).copyInto(coff, 20)

        val headers = dos + coff + optional + sectionHeader
        return headers + ByteArray(sectionFileOffset - headers.size) + sectionBytes
    }

    private fun writeImportDescriptor(section: ByteArrayOutputStream, nameRva: Int) {
        section.write(le32(0))
        section.write(le32(0))
        section.write(le32(0))
        section.write(le32(nameRva))
        section.write(le32(0))
    }

    private fun le16(value: Int): ByteArray =
        byteArrayOf(value.toByte(), (value ushr 8).toByte())

    private fun le32(value: Int): ByteArray = byteArrayOf(
        value.toByte(),
        (value ushr 8).toByte(),
        (value ushr 16).toByte(),
        (value ushr 24).toByte(),
    )

    companion object {
        private const val IMPORT_DIRECTORY_INDEX = 1
        private const val IMPORT_DESCRIPTOR_BYTES = 20
    }
}
