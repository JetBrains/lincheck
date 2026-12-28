// EasyExcel 4.0.3 — shared helpers of the converter-map tests.
import com.alibaba.excel.context.xlsx.DefaultXlsxReadContext
import com.alibaba.excel.converters.Converter
import com.alibaba.excel.converters.ConverterKeyBuild.ConverterKey
import com.alibaba.excel.enums.CellDataTypeEnum
import com.alibaba.excel.read.metadata.ReadWorkbook
import com.alibaba.excel.support.ExcelTypeEnum
import com.alibaba.excel.write.metadata.WriteWorkbook
import com.alibaba.excel.write.metadata.holder.WriteWorkbookHolder
import java.io.ByteArrayOutputStream

/**
 * A custom converter that names the reader or writer that registered it
 * (what `EasyExcel.read(...).registerConverter(new MyConverter())` passes in).
 */
class TagConverter(
    val tag: String,
    private val javaType: Class<*>,
    private val excelType: CellDataTypeEnum,
) : Converter<Any> {
    override fun supportJavaTypeKey(): Class<*> = javaType
    override fun supportExcelTypeKey(): CellDataTypeEnum = excelType
}

/** The read parameters that `registerConverter(converter)` builds (AbstractParameterBuilder.java:44-50). */
fun readWorkbookWith(converter: Converter<*>?): ReadWorkbook {
    val workbook = ReadWorkbook()
    if (converter != null) {
        val list = java.util.ArrayList<Converter<*>>()
        list.add(converter)
        workbook.customConverterList = list
    }
    return workbook
}

/** The write parameters of `EasyExcel.write(outputStream).registerConverter(converter)`. */
fun writeWorkbookWith(converter: Converter<*>?): WriteWorkbook {
    val workbook = WriteWorkbook()
    workbook.outputStream = ByteArrayOutputStream()
    if (converter != null) {
        val list = java.util.ArrayList<Converter<*>>()
        list.add(converter)
        workbook.customConverterList = list
    }
    return workbook
}

/**
 * The tag of the converter that [map] holds for [key]:
 * the registering reader's or writer's tag, `default` for a library converter, `missing` for none.
 */
fun tagOf(map: Map<ConverterKey, Converter<*>>, key: ConverterKey): String {
    val converter = map[key] ?: return "missing"
    return if (converter is TagConverter) converter.tag else "default"
}

/**
 * Builds one read context and one write holder without custom converters before any checked execution,
 * so that class initialisation (loggers, enums, the static converter maps) does not happen inside one.
 * Without custom converters neither touches the shared converter maps.
 */
fun warmUp() {
    DefaultXlsxReadContext(readWorkbookWith(null), ExcelTypeEnum.XLSX)
    WriteWorkbookHolder(writeWorkbookWith(null))
}
