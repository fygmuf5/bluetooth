package com.mcu.bluetooth

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ExampleUnitTest {

    @Test
    fun testColRefToIndex() {
        assertEquals(0, CourseScheduleParser.colRefToIndex("A"))
        assertEquals(0, CourseScheduleParser.colRefToIndex("A1"))
        assertEquals(1, CourseScheduleParser.colRefToIndex("B12"))
        assertEquals(2, CourseScheduleParser.colRefToIndex("C99"))
        assertEquals(25, CourseScheduleParser.colRefToIndex("Z5"))
        assertEquals(26, CourseScheduleParser.colRefToIndex("AA1"))
        assertEquals(27, CourseScheduleParser.colRefToIndex("AB20"))
        assertEquals(-1, CourseScheduleParser.colRefToIndex("123"))
        assertEquals(-1, CourseScheduleParser.colRefToIndex(""))
    }

    @Test
    fun testCleanNumberString() {
        assertEquals("101", CourseScheduleParser.cleanNumberString("101.0"))
        assertEquals("0", CourseScheduleParser.cleanNumberString("0.0"))
        assertEquals("-5", CourseScheduleParser.cleanNumberString("-5.0"))
        assertEquals("F609", CourseScheduleParser.cleanNumberString("F609"))
        assertEquals("人工智慧", CourseScheduleParser.cleanNumberString("\"人工智慧\""))
    }

    @Test
    fun testCsvStandardParsing() {
        val csv = """
            節次,課程名稱,教室
            週二 05-07,人工智慧,F609
            週三 02-04,計算機概論,S210
        """.trimIndent()

        val rows = CourseScheduleParser.parseCsv(ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))
        val schedule = CourseScheduleParser.processRowsToSchedule(rows)

        assertEquals(2, schedule.size)
        assertEquals(ScheduleItem("週二 05-07", "人工智慧", "F609"), schedule[0])
        assertEquals(ScheduleItem("週三 02-04", "計算機概論", "S210"), schedule[1])
    }

    @Test
    fun testCsvSchoolHeadersAndReversedCols() {
        // School table with many columns
        val csv = """
            開課代碼,學分,科目名稱,授課教師,上課時間,上課地點
            CS101,3,人工智慧,林老師,週二 05-07,F609
            EE201,3,計算機概論,王老師,週三 02-04,S210
        """.trimIndent()

        val rows = CourseScheduleParser.parseCsv(ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))
        val schedule = CourseScheduleParser.processRowsToSchedule(rows)

        assertEquals(2, schedule.size)
        assertEquals(ScheduleItem("週二 05-07", "人工智慧", "F609"), schedule[0])
        assertEquals(ScheduleItem("週三 02-04", "計算機概論", "S210"), schedule[1])
    }

    @Test
    fun testCsvWithQuotedFieldsAndCommas() {
        val csv = """
            "節次","課程名稱","教室"
            "週二 05-07","人工智慧, 進階版","F609"
        """.trimIndent()

        val rows = CourseScheduleParser.parseCsv(ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))
        val schedule = CourseScheduleParser.processRowsToSchedule(rows)

        assertEquals(1, schedule.size)
        assertEquals(ScheduleItem("週二 05-07", "人工智慧, 進階版", "F609"), schedule[0])
    }

    @Test
    fun testCsvMatrixFormat() {
        val csv = """
            節次,星期一,星期二,星期三,星期四,星期五
            02-04,,,計算機概論 (S210),模型 (英) (S401),
            05-07,,人工智慧 (F609),,,
        """.trimIndent()

        val rows = CourseScheduleParser.parseCsv(ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))
        val schedule = CourseScheduleParser.processRowsToSchedule(rows)
        println("Matrix schedule: $schedule")

        assertEquals(3, schedule.size)
        assertTrue(schedule.any { it.period == "週三 02-04" && it.courseName == "計算機概論" && it.location == "S210" })
        assertTrue(schedule.any { it.period == "週四 02-04" && it.courseName == "模型 (英)" && it.location == "S401" })
        assertTrue(schedule.any { it.period == "週二 05-07" && it.courseName == "人工智慧" && it.location == "F609" })
    }

    @Test
    fun testXlsxWithSharedStringsParsing() {
        // Build a mock XLSX file in memory
        val tempFile = File.createTempFile("test_schedule_", ".xlsx")
        try {
            ZipOutputStream(FileOutputStream(tempFile)).use { zos ->
                // Shared strings
                zos.putNextEntry(ZipEntry("xl/sharedStrings.xml"))
                val sstXml = """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="6" uniqueCount="6">
                        <si><t>節次</t></si>
                        <si><t>課程名稱</t></si>
                        <si><t>教室</t></si>
                        <si><t>週二 05-07</t></si>
                        <si><t>人工智慧</t></si>
                        <si><t>F609</t></si>
                    </sst>
                """.trimIndent()
                zos.write(sstXml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()

                // Worksheet
                zos.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
                val sheetXml = """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                        <sheetData>
                            <row r="1">
                                <c r="A1" t="s"><v>0</v></c>
                                <c r="B1" t="s"><v>1</v></c>
                                <c r="C1" t="s"><v>2</v></c>
                            </row>
                            <row r="2">
                                <c r="A2" t="s"><v>3</v></c>
                                <c r="B2" t="s"><v>4</v></c>
                                <c r="C2" t="s"><v>5</v></c>
                            </row>
                        </sheetData>
                    </worksheet>
                """.trimIndent()
                zos.write(sheetXml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            val rows = CourseScheduleParser.parseXlsxFile(tempFile)
            val schedule = CourseScheduleParser.processRowsToSchedule(rows)

            assertEquals(1, schedule.size)
            assertEquals(ScheduleItem("週二 05-07", "人工智慧", "F609"), schedule[0])
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testXlsxWithInlineStringsParsing() {
        val tempFile = File.createTempFile("test_inline_", ".xlsx")
        try {
            ZipOutputStream(FileOutputStream(tempFile)).use { zos ->
                zos.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
                val sheetXml = """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                        <sheetData>
                            <row r="1">
                                <c r="A1" t="inlineStr"><is><t>週五 06-08</t></is></c>
                                <c r="B1" t="inlineStr"><is><t>電資探索</t></is></c>
                                <c r="C1" t="inlineStr"><is><t>S105</t></is></c>
                            </row>
                        </sheetData>
                    </worksheet>
                """.trimIndent()
                zos.write(sheetXml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            val rows = CourseScheduleParser.parseXlsxFile(tempFile)
            val schedule = CourseScheduleParser.processRowsToSchedule(rows)

            assertEquals(1, schedule.size)
            assertEquals(ScheduleItem("週五 06-08", "電資探索", "S105"), schedule[0])
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testStudentRosterWithHeaderAndIgnoredLastCol() {
        val csv = """
            名字,姓氏,編號,最後一欄未知資訊
            大明,王,12360615,ABC
            小華,陳,12360596,XYZ
        """.trimIndent()

        val rows = CourseScheduleParser.parseCsv(ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))
        assertTrue(CourseScheduleParser.isStudentRoster(rows))

        val students = CourseScheduleParser.parseStudentRosterRows(rows)
        assertEquals(2, students.size)
        // 依學號大小由小到大排序 (12360596 < 12360615)
        assertEquals(StudentItem(id = "12360596", name = "陳小華", firstName = "小華", lastName = "陳"), students[0])
        assertEquals(StudentItem(id = "12360615", name = "王大明", firstName = "大明", lastName = "王"), students[1])
    }

    @Test
    fun testStudentRosterSortedByStudentId() {
        val csv = """
            名字,姓氏,編號,最後一欄未知資訊
            冠宇,張,12363033,ABC
            大華,李,12360305,DEF
            美美,林,12360651,GHI
            小華,陳,12360596,JKL
            大明,王,12360615,MNO
        """.trimIndent()

        val rows = CourseScheduleParser.parseCsv(ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))
        val students = CourseScheduleParser.parseStudentRosterRows(rows)

        assertEquals(5, students.size)
        val expectedOrder = listOf("12360305", "12360596", "12360615", "12360651", "12363033")
        assertEquals(expectedOrder, students.map { it.id })
    }

    @Test
    fun testCompareStudentIds() {
        // 數值比較 (非字串字典序：例如 9012 < 10012，若字串字典序則 "10012" < "9012")
        assertTrue(CourseScheduleParser.compareStudentIds("9012", "10012") < 0)
        assertTrue(CourseScheduleParser.compareStudentIds("10012", "9012") > 0)
        assertEquals(0, CourseScheduleParser.compareStudentIds("12360615", "12360615"))

        // 同長度數值學號
        assertTrue(CourseScheduleParser.compareStudentIds("12360305", "12360596") < 0)
        assertTrue(CourseScheduleParser.compareStudentIds("12360596", "12360615") < 0)
        assertTrue(CourseScheduleParser.compareStudentIds("12360615", "12360651") < 0)
        assertTrue(CourseScheduleParser.compareStudentIds("12360651", "12363033") < 0)

        // 含字母時退回自然字典序比較
        assertTrue(CourseScheduleParser.compareStudentIds("A123", "B123") < 0)
    }

    @Test
    fun testStudentRosterWithoutHeaderAndIgnoredLastCol() {
        // 沒有標題列，直接為 "名字"、"姓氏"、"編號"、"末欄未知"
        val csv = """
            大明,王,12360615,100
            美美,林,12360651,95
        """.trimIndent()

        val rows = CourseScheduleParser.parseCsv(ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))
        assertTrue(CourseScheduleParser.isStudentRoster(rows))

        val students = CourseScheduleParser.parseStudentRosterRows(rows)
        assertEquals(2, students.size)
        assertEquals(StudentItem(id = "12360615", name = "王大明", firstName = "大明", lastName = "王"), students[0])
        assertEquals(StudentItem(id = "12360651", name = "林美美", firstName = "美美", lastName = "林"), students[1])
    }

    @Test
    fun testStudentRosterInXlsx() {
        val tempFile = File.createTempFile("test_student_roster_", ".xlsx")
        try {
            ZipOutputStream(FileOutputStream(tempFile)).use { zos ->
                zos.putNextEntry(ZipEntry("xl/sharedStrings.xml"))
                val sstXml = """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="8" uniqueCount="8">
                        <si><t>名字</t></si>
                        <si><t>姓氏</t></si>
                        <si><t>編號</t></si>
                        <si><t>未知名稱</t></si>
                        <si><t>冠宇</t></si>
                        <si><t>張</t></si>
                        <si><t>12363033</t></si>
                        <si><t>已選課</t></si>
                    </sst>
                """.trimIndent()
                zos.write(sstXml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
                val sheetXml = """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                        <sheetData>
                            <row r="1">
                                <c r="A1" t="s"><v>0</v></c>
                                <c r="B1" t="s"><v>1</v></c>
                                <c r="C1" t="s"><v>2</v></c>
                                <c r="D1" t="s"><v>3</v></c>
                            </row>
                            <row r="2">
                                <c r="A2" t="s"><v>4</v></c>
                                <c r="B2" t="s"><v>5</v></c>
                                <c r="C2" t="s"><v>6</v></c>
                                <c r="D2" t="s"><v>7</v></c>
                            </row>
                        </sheetData>
                    </worksheet>
                """.trimIndent()
                zos.write(sheetXml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            val rows = CourseScheduleParser.parseXlsxFile(tempFile)
            assertTrue(CourseScheduleParser.isStudentRoster(rows))

            val students = CourseScheduleParser.parseStudentRosterRows(rows)
            assertEquals(1, students.size)
            assertEquals("12363033", students[0].id)
            assertEquals("張冠宇", students[0].name)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testCourseNameExtractionAndMatching() {
        assertEquals("人工智慧", CourseScheduleParser.extractCourseNameFromFileName("人工智慧.xlsx"))
        assertEquals("計算機概論", CourseScheduleParser.extractCourseNameFromFileName("計算機概論_學生名單.xlsx"))
        assertEquals("電資探索", CourseScheduleParser.extractCourseNameFromFileName("電資探索_名單.csv"))

        val courses = listOf(
            ScheduleItem("週二 05-07", "人工智慧", "F609"),
            ScheduleItem("週三 02-04", "計算機概論", "S210")
        )

        val matched = CourseScheduleParser.findMatchingCourse(courses, "人工智慧")
        assertNotNull(matched)
        assertEquals("人工智慧", matched?.courseName)

        val matchedWithLoc = CourseScheduleParser.findMatchingCourse(courses, "人工智慧 (F609)")
        assertNotNull(matchedWithLoc)
        assertEquals("人工智慧", matchedWithLoc?.courseName)
    }

    @Test
    fun testFormatStudentName() {
        assertEquals("王大明", CourseScheduleParser.formatStudentName("大明", "王"))
        assertEquals("John Doe", CourseScheduleParser.formatStudentName("John", "Doe"))
        assertEquals("小明", CourseScheduleParser.formatStudentName("小明", ""))
        assertEquals("陳", CourseScheduleParser.formatStudentName("", "陳"))
    }

    @Test
    fun testScientificNotationAndNormalizeStudentId() {
        assertEquals("15362485", CourseScheduleParser.cleanNumberString("1.5362485E7"))
        assertEquals("15362485", CourseScheduleParser.cleanNumberString("1.5362485e7"))
        assertEquals("15362485", CourseScheduleParser.cleanNumberString("1.5362485E+07"))
        assertEquals("15362480", CourseScheduleParser.cleanNumberString("1.536248E7"))
        assertEquals("10000000", CourseScheduleParser.cleanNumberString("1.0E7"))
        assertEquals("15362485", CourseScheduleParser.cleanNumberString("15362485.00"))
        assertEquals("09362485", CourseScheduleParser.cleanNumberString("=\"09362485\""))
        assertEquals("00123456", CourseScheduleParser.cleanNumberString("00123456"))

        assertEquals("10000000", CourseScheduleParser.normalizeStudentId("1E7"))
        assertEquals("15362485", CourseScheduleParser.normalizeStudentId("'15362485"))
        assertEquals("09362485", CourseScheduleParser.normalizeStudentId("9.362485E6", padToEightDigits = true))
    }

    @Test
    fun testXlsxNumericScientificNotationStudentIds() {
        val tempFile = File.createTempFile("test_sci_roster_", ".xlsx")
        try {
            ZipOutputStream(FileOutputStream(tempFile)).use { zos ->
                zos.putNextEntry(ZipEntry("xl/sharedStrings.xml"))
                val sstXml = """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="9" uniqueCount="9">
                        <si><t>名字</t></si>
                        <si><t>姓氏</t></si>
                        <si><t>編號</t></si>
                        <si><t>大明</t></si>
                        <si><t>王</t></si>
                        <si><t>小華</t></si>
                        <si><t>陳</t></si>
                        <si><t>美美</t></si>
                        <si><t>林</t></si>
                    </sst>
                """.trimIndent()
                zos.write(sstXml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
                val sheetXml = """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                        <sheetData>
                            <row r="1">
                                <c r="A1" t="s"><v>0</v></c>
                                <c r="B1" t="s"><v>1</v></c>
                                <c r="C1" t="s"><v>2</v></c>
                            </row>
                            <row r="2">
                                <c r="A2" t="s"><v>3</v></c>
                                <c r="B2" t="s"><v>4</v></c>
                                <c r="C2"><v>1.5362485E7</v></c>
                            </row>
                            <row r="3">
                                <c r="A3" t="s"><v>5</v></c>
                                <c r="B3" t="s"><v>6</v></c>
                                <c r="C3" t="n"><v>1.536248E7</v></c>
                            </row>
                            <row r="4">
                                <c r="A4" t="s"><v>7</v></c>
                                <c r="B4" t="s"><v>8</v></c>
                                <c r="C4"><v>9.362485E6</v></c>
                            </row>
                        </sheetData>
                    </worksheet>
                """.trimIndent()
                zos.write(sheetXml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            val rows = CourseScheduleParser.parseXlsxFile(tempFile)
            assertTrue(CourseScheduleParser.isStudentRoster(rows))

            val students = CourseScheduleParser.parseStudentRosterRows(rows)
            assertEquals(3, students.size)
            assertEquals("09362485", students[0].id)
            assertEquals("林美美", students[0].name)
            assertEquals("15362480", students[1].id)
            assertEquals("陳小華", students[1].name)
            assertEquals("15362485", students[2].id)
            assertEquals("王大明", students[2].name)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun testCsvScientificNotationAndLegacyHeaders() {
        val csv = """
            課程名稱,學號,姓名,備註
            人工智慧,1.5362485E+07,王大明,正常
            人工智慧,="09362485",林美美,正常
        """.trimIndent()

        val rows = CourseScheduleParser.parseCsv(ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))
        assertTrue(CourseScheduleParser.isStudentRoster(rows))

        val students = CourseScheduleParser.parseStudentRosterRows(rows)
        assertEquals(2, students.size)
        assertEquals(StudentItem(id = "09362485", name = "林美美", firstName = "", lastName = ""), students[0])
        assertEquals(StudentItem(id = "15362485", name = "王大明", firstName = "", lastName = ""), students[1])
    }

    @Test
    fun testHeaderlessRosterWithScientificNotationId() {
        val csv = """
            1.5362485E7,王大明
            1.2360615E7,陳小華
        """.trimIndent()

        val rows = CourseScheduleParser.parseCsv(ByteArrayInputStream(csv.toByteArray(Charsets.UTF_8)))
        val students = CourseScheduleParser.parseStudentRosterRows(rows)
        assertEquals(2, students.size)
        assertEquals("12360615", students[0].id)
        assertEquals("陳小華", students[0].name)
        assertEquals("15362485", students[1].id)
        assertEquals("王大明", students[1].name)
    }

    @Test
    fun testLegacySpreadsheetMlXmlAndHtmlXls() {
        val xmlXls = """
            <?xml version="1.0"?>
            <?mso-application progid="Excel.Sheet"?>
            <Workbook xmlns="urn:schemas-microsoft-com:office:spreadsheet"
                      xmlns:ss="urn:schemas-microsoft-com:office:spreadsheet">
                <Worksheet ss:Name="Sheet1">
                    <Table>
                        <Row>
                            <Cell><Data ss:Type="String">學號</Data></Cell>
                            <Cell><Data ss:Type="String">姓名</Data></Cell>
                        </Row>
                        <Row>
                            <Cell><Data ss:Type="Number">1.5362485E7</Data></Cell>
                            <Cell><Data ss:Type="String">王大明</Data></Cell>
                        </Row>
                    </Table>
                </Worksheet>
            </Workbook>
        """.trimIndent()

        val xmlRows = CourseScheduleParser.parseCsv(ByteArrayInputStream(xmlXls.toByteArray(Charsets.UTF_8)))
        val xmlStudents = CourseScheduleParser.parseStudentRosterRows(xmlRows)
        assertEquals(1, xmlStudents.size)
        assertEquals("15362485", xmlStudents[0].id)
        assertEquals("王大明", xmlStudents[0].name)

        val htmlXls = """
            <html><body><table>
                <tr><th>名字</th><th>姓氏</th><th>編號</th></tr>
                <tr><td>大明</td><td>王</td><td>1.5362485E7</td></tr>
            </table></body></html>
        """.trimIndent()

        val htmlRows = CourseScheduleParser.parseCsv(ByteArrayInputStream(htmlXls.toByteArray(Charsets.UTF_8)))
        val htmlStudents = CourseScheduleParser.parseStudentRosterRows(htmlRows)
        assertEquals(1, htmlStudents.size)
        assertEquals("15362485", htmlStudents[0].id)
        assertEquals("王大明", htmlStudents[0].name)
    }

    @Test
    fun testLegacyBinaryBiff8Xls() {
        // Build a minimal valid OLE2 + BIFF8 .xls byte array in memory
        val workbookBytes = buildMinimalBiff8Workbook(
            headers = listOf("名字", "姓氏", "編號"),
            firstName = "大明",
            lastName = "王",
            studentIdNumeric = 15362485.0
        )
        val ole2Bytes = wrapInOle2Workbook(workbookBytes)

        val rows = CourseScheduleParser.parseCsv(ByteArrayInputStream(ole2Bytes))
        assertTrue(CourseScheduleParser.isStudentRoster(rows))
        val students = CourseScheduleParser.parseStudentRosterRows(rows)
        assertEquals(1, students.size)
        assertEquals("15362485", students[0].id)
        assertEquals("王大明", students[0].name)
    }

    private fun buildMinimalBiff8Workbook(
        headers: List<String>,
        firstName: String,
        lastName: String,
        studentIdNumeric: Double
    ): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeRec(type: Int, payload: ByteArray) {
            val hdr = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            hdr.putShort(type.toShort())
            hdr.putShort(payload.size.toShort())
            out.write(hdr.array())
            out.write(payload)
        }

        // Globals BOF (type 0x0809, subtype 0x0005)
        val globalsBof = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0x0600).putShort(0x0005).array()
        writeRec(0x0809, globalsBof)

        // SST with 5 strings
        val allStrings = headers + listOf(firstName, lastName)
        val sstOut = ByteArrayOutputStream()
        val sstHdr = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(allStrings.size).putInt(allStrings.size).array()
        sstOut.write(sstHdr)
        for (s in allStrings) {
            val utf16 = s.toByteArray(Charsets.UTF_16LE)
            val sHdr = ByteBuffer.allocate(3).order(ByteOrder.LITTLE_ENDIAN)
            sHdr.putShort(s.length.toShort())
            sHdr.put(0x01) // UTF-16LE flag
            sstOut.write(sHdr.array())
            sstOut.write(utf16)
        }
        writeRec(0x00FC, sstOut.toByteArray())
        writeRec(0x000A, ByteArray(0)) // Globals EOF

        // Worksheet BOF (subtype 0x0010)
        val sheetBof = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(0x0600).putShort(0x0010).array()
        writeRec(0x0809, sheetBof)

        fun writeLabelSst(row: Int, col: Int, sstIdx: Int) {
            val p = ByteBuffer.allocate(10).order(ByteOrder.LITTLE_ENDIAN)
                .putShort(row.toShort()).putShort(col.toShort()).putShort(0).putInt(sstIdx).array()
            writeRec(0x00FD, p)
        }

        writeLabelSst(0, 0, 0)
        writeLabelSst(0, 1, 1)
        writeLabelSst(0, 2, 2)
        writeLabelSst(1, 0, 3)
        writeLabelSst(1, 1, 4)

        val numPayload = ByteBuffer.allocate(14).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(1).putShort(2).putShort(0).putDouble(studentIdNumeric).array()
        writeRec(0x0203, numPayload)
        writeRec(0x000A, ByteArray(0)) // Sheet EOF

        return out.toByteArray()
    }

    private fun wrapInOle2Workbook(workbookStream: ByteArray): ByteArray {
        val sectorSize = 512
        // Make sure stream is >= 4096 bytes so it uses regular FAT sectors cleanly
        val paddedLen = maxOf(4096, ((workbookStream.size + sectorSize - 1) / sectorSize) * sectorSize)
        val wbSectorsCount = paddedLen / sectorSize
        // Sector layout:
        // 0: FAT
        // 1: Directory
        // 2..(2 + wbSectorsCount - 1): Workbook stream
        val totalSectors = 2 + wbSectorsCount
        val fileBytes = ByteArray((totalSectors + 1) * sectorSize)
        val buf = ByteBuffer.wrap(fileBytes).order(ByteOrder.LITTLE_ENDIAN)

        // Header (sector -1, offset 0..511)
        val magic = byteArrayOf(
            0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(),
            0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte()
        )
        System.arraycopy(magic, 0, fileBytes, 0, magic.size)
        buf.putShort(24, 0x003E) // minor version
        buf.putShort(26, 0x0003) // major version 3
        buf.putShort(28, 0xFFFE.toShort()) // little-endian
        buf.putShort(30, 9) // sector shift (512)
        buf.putShort(32, 6) // mini sector shift (64)
        buf.putInt(44, 1) // num FAT sectors
        buf.putInt(48, 1) // first dir sector = 1
        buf.putInt(56, 4096) // mini stream cutoff
        buf.putInt(60, -2) // no miniFAT
        buf.putInt(68, -2) // no DIFAT
        buf.putInt(76, 0) // DIFAT[0] = sector 0 (FAT)
        for (i in 1 until 109) buf.putInt(76 + i * 4, -1)

        // Sector 0: FAT
        val fatOff = sectorSize
        buf.putInt(fatOff + 0 * 4, -3) // FAT sector
        buf.putInt(fatOff + 1 * 4, -2) // Directory end of chain
        for (s in 0 until wbSectorsCount) {
            val cur = 2 + s
            val next = if (s + 1 < wbSectorsCount) cur + 1 else -2
            buf.putInt(fatOff + cur * 4, next)
        }
        for (s in totalSectors until 128) buf.putInt(fatOff + s * 4, -1)

        // Sector 1: Directory (Root Entry + Workbook)
        val dirOff = 2 * sectorSize
        val rootName = "Root Entry".toByteArray(Charsets.UTF_16LE)
        System.arraycopy(rootName, 0, fileBytes, dirOff, rootName.size)
        buf.putShort(dirOff + 64, (rootName.size + 2).toShort())
        fileBytes[dirOff + 66] = 5 // Root Storage
        buf.putInt(dirOff + 116, -2)
        buf.putInt(dirOff + 120, 0)

        val wbDirOff = dirOff + 128
        val wbName = "Workbook".toByteArray(Charsets.UTF_16LE)
        System.arraycopy(wbName, 0, fileBytes, wbDirOff, wbName.size)
        buf.putShort(wbDirOff + 64, (wbName.size + 2).toShort())
        fileBytes[wbDirOff + 66] = 2 // Stream
        buf.putInt(wbDirOff + 116, 2) // start sector = 2
        buf.putInt(wbDirOff + 120, workbookStream.size)

        // Workbook stream data starting at sector 2
        System.arraycopy(workbookStream, 0, fileBytes, 3 * sectorSize, workbookStream.size)
        return fileBytes
    }
}