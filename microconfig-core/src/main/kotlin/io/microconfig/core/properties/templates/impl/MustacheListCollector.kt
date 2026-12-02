package io.microconfig.core.properties.templates.impl

import com.samskivert.mustache.DefaultCollector
import com.samskivert.mustache.Mustache.VariableFetcher
import com.samskivert.mustache.Template.NO_FETCHER_FOUND

internal object MustacheListCollector : DefaultCollector() {
    private const val MARKER = "|>"
    private const val FIELD = "[\\p{L}_][\\p{L}\\p{N}_]*"
    private const val DELIMITER = "[\\p{P}\\p{S}&&[^_,]]+"
    private val field = Regex(FIELD)
    private val delimiter = Regex(DELIMITER)
    private val fieldPattern = Regex("$FIELD(?:$DELIMITER$FIELD)*(?:$DELIMITER)?")

    override fun createFetcher(context: Any, name: String): VariableFetcher? {
        val separator = name.indexOf(MARKER)
        if (separator <= 0 || context !is Map<*, *>) return super.createFetcher(context, name)
        val sourceKey = name.substring(0, separator)
        val parseItem = itemParser(name.substring(separator + MARKER.length))
            ?: return super.createFetcher(context, name)
        return VariableFetcher { model, _ -> readList(model as Map<*, *>, sourceKey, parseItem) }
    }

    private fun itemParser(pattern: String): ((String) -> Map<String, String>)? {
        if (!fieldPattern.matches(pattern)) return null
        val fields = field.findAll(pattern).map { it.value }.toList()
        val delimiters = delimiter.findAll(pattern).map { it.value }.toList()
        return { item -> parseFields(item, fields, delimiters) }
    }

    private fun parseFields(item: String, fields: List<String>, delimiters: List<String>): Map<String, String> {
        require(fields.distinct().size == fields.size) { "Field names must be distinct" }
        val valueByField = linkedMapOf<String, String>()
        var start = 0
        delimiters.forEachIndexed { index, delimiter ->
            val end = item.indexOf(delimiter, start)
            require(end >= 0) { "Expected '$delimiter' after field '${fields[index]}'" }
            valueByField[fields[index]] = fieldValue(item.substring(start, end), fields[index])
            start = end + delimiter.length
        }
        if (fields.size == delimiters.size) return valueByField
        val lastField = fields.last()
        valueByField[lastField] = fieldValue(item.substring(start), lastField)
        return valueByField
    }

    private fun fieldValue(value: String, field: String): String {
        val trimmed = value.trim()
        require(trimmed.isNotEmpty()) { "Expected a non-empty value for field '$field'" }
        return trimmed
    }

    private fun readList(
        valueByKey: Map<*, *>,
        sourceKey: String,
        parseItem: (String) -> Map<String, String>,
    ): Any? {
        val value = valueByKey[sourceKey] ?: return if (sourceKey in valueByKey) null else NO_FETCHER_FOUND
        val text = when (value) {
            is String -> value
            is Number -> value.toString()
            else -> throw IllegalArgumentException("Expected a comma-separated string or a number for '$sourceKey'")
        }
        if (text.isBlank()) return emptyList<Map<String, String>>()
        return text.split(',').map { parseItem(it.trim()) }
    }
}
