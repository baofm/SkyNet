package com.skynet.capture.core

import com.google.protobuf.ByteString
import com.google.protobuf.CodedInputStream
import com.google.protobuf.InvalidProtocolBufferException
import com.google.protobuf.WireFormat
import com.squareup.wire.schema.EnumType
import com.squareup.wire.schema.MessageType
import com.squareup.wire.schema.ProtoType
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Base64

/** One budget covers all frames, nested messages, map entries and packed elements. */
internal class ProtobufFields(private val definition: ProtobufMessage?) {
    private var remaining = 16_384
    private var abortedStream: CodedInputStream? = null
    private val messages = mutableMapOf<String, ProtobufMessage>()
    var exhausted = false
        private set
    var hasUnknown = false
        private set
    var hasMismatch = false
        private set

    fun message(
        input: CodedInputStream,
        depth: Int = 0,
        allowPartial: Boolean = false,
        binding: ProtobufMessage? = definition,
        endGroupNumber: Int? = null
    ): JsonObject {
        val known = linkedMapOf<String, JsonElement>()
        val unknown = linkedMapOf<String, MutableList<JsonElement>>()
        val repeated = mutableMapOf<String, MutableList<JsonElement>>()
        val maps = mutableMapOf<String, MutableMap<String, JsonElement>>()
        var groupEnded = endGroupNumber == null
        var budgetStopped = false
        try {
            while (abortedStream !== input && !input.isAtEnd) {
                if (!takeField()) {
                    budgetStopped = true
                    break
                }
                val tag = input.readTag()
                val number = WireFormat.getTagFieldNumber(tag)
                val wire = WireFormat.getTagWireType(tag)
                if (wire == WireFormat.WIRETYPE_END_GROUP) {
                    if (number != endGroupNumber) throw InvalidProtocolBufferException("Unexpected end-group tag")
                    groupEnded = true
                    break
                }
                val field = binding?.fields?.get(number)
                val type = field?.type
                val packed = field?.isRepeated == true && type != null && packable(type) && wire == 2
                if (type == null || (!packed && wire != wireType(type))) {
                    if (binding != null) {
                        hasUnknown = true
                        if (field != null) hasMismatch = true
                    }
                    val key = if (binding == null) number.toString() else "field_" + number
                    val value = untyped(input, wire, depth, number, allowPartial)
                    unknown.getOrPut(key) { mutableListOf() }.add(value)
                    continue
                }
                val name = field.name
                when {
                    type.isMap -> {
                        val bytes = input.readBytes()
                        if (depth >= MAX_DEPTH) {
                            exhausted = true
                            break
                        }
                        val entry = mapEntry(bytes.newCodedInput(), type, binding, depth + 1)
                        val values = maps.getOrPut(name) { linkedMapOf() }
                        values[entry.key] = entry.value
                        known[name] = JsonObject(values)
                        if (entry.hasUnknown) {
                            unknown.getOrPut("field_" + number) { mutableListOf() }.add(base64(bytes))
                        }
                    }
                    field.isRepeated -> {
                        val values = repeated.getOrPut(name) { mutableListOf() }
                        if (packed) {
                            val packedInput = input.readBytes().newCodedInput()
                            while (!packedInput.isAtEnd && takeField()) values.add(typed(packedInput, type, binding, depth))
                        } else {
                            values.add(typed(input, type, binding, depth))
                        }
                        known[name] = JsonArray(values)
                    }
                    else -> {
                        val value = typed(input, type, binding, depth)
                        if (field.isOneOf) {
                            binding.type.oneOfs.firstOrNull { group -> group.fields.any { it.tag == number } }
                                ?.fields?.filter { it.tag != number }?.forEach { known.remove(it.name) }
                        }
                        known[name] = if (binding.schema.getType(type) is MessageType) {
                            mergeMessage(known[name], value, ProtobufMessage(binding.schema, binding.schema.getType(type) as MessageType))
                        } else value
                    }
                }
            }
        } catch (e: InvalidProtocolBufferException) {
            if (!allowPartial) throw e
            abortedStream = input
        }
        if (!groupEnded && !budgetStopped) {
            if (!allowPartial) throw InvalidProtocolBufferException("Unexpected end of group")
            abortedStream = input
        }
        val extra = JsonObject(unknown.mapValues { (_, values) -> values.singleOrNull() ?: JsonArray(values) })
        if (binding == null) return extra
        if (extra.isNotEmpty()) known["@unknown"] = extra
        return JsonObject(known)
    }

    private fun takeField(): Boolean {
        if (remaining > 0) {
            remaining--
            return true
        }
        exhausted = true
        return false
    }

    private fun typed(input: CodedInputStream, type: ProtoType, binding: ProtobufMessage, depth: Int): JsonElement =
        when (type) {
            ProtoType.BOOL -> JsonPrimitive(input.readBool())
            ProtoType.INT32 -> JsonPrimitive(input.readInt32())
            ProtoType.UINT32 -> JsonPrimitive(input.readUInt32().toLong() and 0xffffffffL)
            ProtoType.SINT32 -> JsonPrimitive(input.readSInt32())
            ProtoType.INT64 -> signed(input.readInt64())
            ProtoType.SINT64 -> signed(input.readSInt64())
            ProtoType.UINT64 -> unsigned(input.readUInt64())
            ProtoType.FIXED32 -> JsonPrimitive(input.readFixed32().toLong() and 0xffffffffL)
            ProtoType.SFIXED32 -> JsonPrimitive(input.readSFixed32())
            ProtoType.FIXED64 -> unsigned(input.readFixed64())
            ProtoType.SFIXED64 -> signed(input.readSFixed64())
            ProtoType.FLOAT -> floating(input.readFloat().toDouble())
            ProtoType.DOUBLE -> floating(input.readDouble())
            ProtoType.STRING -> input.readStringRequireUtf8().let { EncodedJsonPreview.value(it) ?: JsonPrimitive(it) }
            ProtoType.BYTES -> JsonPrimitive(Base64.getEncoder().encodeToString(input.readByteArray()))
            else -> when (val declaration = binding.schema.getType(type)) {
                is EnumType -> {
                    val number = input.readEnum()
                    declaration.constant(number)?.let { JsonPrimitive(it.name) } ?: JsonPrimitive(number)
                }
                is MessageType -> {
                    val bytes = input.readBytes()
                    if (depth >= MAX_DEPTH) {
                        exhausted = true
                        base64(bytes)
                    } else {
                        val child = messages.getOrPut(type.toString()) { ProtobufMessage(binding.schema, declaration) }
                        message(bytes.newCodedInput(), depth + 1, binding = child)
                    }
                }
                else -> throw InvalidProtocolBufferException("Unresolved Protobuf type: " + type)
            }
        }

    private class MapEntry(val key: String, val value: JsonElement, val hasUnknown: Boolean)

    private fun mapEntry(input: CodedInputStream, type: ProtoType, binding: ProtobufMessage, depth: Int): MapEntry {
        val keyType = requireNotNull(type.keyType)
        val valueType = requireNotNull(type.valueType)
        var key = defaultValue(keyType, binding)
        var value = defaultValue(valueType, binding)
        var unknown = false
        while (!input.isAtEnd && takeField()) {
            val tag = input.readTag()
            val wire = WireFormat.getTagWireType(tag)
            when (WireFormat.getTagFieldNumber(tag)) {
                1 -> if (wire == wireType(keyType)) {
                    // Map keys must remain strings, including strings containing encoded JSON.
                    key = if (keyType == ProtoType.STRING) JsonPrimitive(input.readStringRequireUtf8())
                    else typed(input, keyType, binding, depth)
                } else { hasMismatch = true; unknown = true; skip(input, tag) }
                2 -> if (wire == wireType(valueType)) value = typed(input, valueType, binding, depth)
                else { hasMismatch = true; unknown = true; skip(input, tag) }
                else -> { hasUnknown = true; unknown = true; skip(input, tag) }
            }
        }
        return MapEntry((key as JsonPrimitive).content, value, unknown)
    }

    private fun skip(input: CodedInputStream, tag: Int) {
        if (WireFormat.getTagWireType(tag) == WireFormat.WIRETYPE_START_GROUP) {
            skipGroup(input, WireFormat.getTagFieldNumber(tag))
        } else if (!input.skipField(tag)) {
            throw InvalidProtocolBufferException("Unexpected end-group tag")
        }
    }

    private fun defaultValue(type: ProtoType, binding: ProtobufMessage): JsonElement = when (type) {
        ProtoType.STRING, ProtoType.BYTES -> JsonPrimitive("")
        ProtoType.BOOL -> JsonPrimitive(false)
        else -> when (val declaration = binding.schema.getType(type)) {
            is MessageType -> JsonObject(emptyMap())
            is EnumType -> declaration.constant(0)?.let { JsonPrimitive(it.name) } ?: JsonPrimitive(0)
            else -> JsonPrimitive(0)
        }
    }

    private fun wireType(type: ProtoType): Int = when (type) {
        ProtoType.DOUBLE, ProtoType.FIXED64, ProtoType.SFIXED64 -> 1
        ProtoType.FLOAT, ProtoType.FIXED32, ProtoType.SFIXED32 -> 5
        ProtoType.STRING, ProtoType.BYTES -> 2
        else -> if (type.isMap || (!type.isScalar && definition?.schema?.getType(type) !is EnumType)) 2 else 0
    }

    private fun packable(type: ProtoType): Boolean = type != ProtoType.STRING && type != ProtoType.BYTES &&
        (type.isScalar || definition?.schema?.getType(type) is EnumType)

    private fun untyped(
        input: CodedInputStream,
        wire: Int,
        depth: Int,
        fieldNumber: Int,
        allowPartial: Boolean
    ): JsonElement = when (wire) {
        0 -> unsigned(input.readUInt64())
        1 -> JsonPrimitive("0x" + input.readFixed64().toULong().toString(16).padStart(16, '0'))
        5 -> JsonPrimitive("0x" + input.readFixed32().toUInt().toString(16).padStart(8, '0'))
        2 -> {
            val bytes = input.readBytes()
            if (bytes.isValidUtf8 && bytes.toStringUtf8().none { it.isISOControl() && it !in "\t\n\r" }) {
                val text = bytes.toStringUtf8()
                EncodedJsonPreview.value(text) ?: JsonPrimitive(text)
            } else if (depth < MAX_DEPTH) {
                val previousExhausted = exhausted
                try {
                    message(bytes.newCodedInput(), depth + 1, binding = null)
                } catch (_: InvalidProtocolBufferException) {
                    if (remaining > 0) exhausted = previousExhausted
                    base64(bytes)
                }
            } else base64(bytes)
        }
        WireFormat.WIRETYPE_START_GROUP -> if (depth < MAX_DEPTH) {
            message(input, depth + 1, allowPartial, binding = null, endGroupNumber = fieldNumber)
        } else {
            skipGroup(input, fieldNumber)
            exhausted = true
            JsonObject(mapOf("truncated" to JsonPrimitive(true)))
        }
        else -> throw InvalidProtocolBufferException("Unsupported wire type")
    }

    /** Skip a legacy group iteratively so deeply nested input cannot consume the call stack. */
    private fun skipGroup(input: CodedInputStream, firstNumber: Int) {
        val groups = mutableListOf(firstNumber)
        var reachedEnd = false
        while (groups.isNotEmpty()) {
            if (input.isAtEnd) {
                reachedEnd = true
                break
            }
            if (!takeField()) break
            val tag = input.readTag()
            if (tag == 0) {
                reachedEnd = true
                break
            }
            val number = WireFormat.getTagFieldNumber(tag)
            when (WireFormat.getTagWireType(tag)) {
                WireFormat.WIRETYPE_START_GROUP -> groups += number
                WireFormat.WIRETYPE_END_GROUP -> {
                    if (number != groups.last()) throw InvalidProtocolBufferException("Unexpected end-group tag")
                    groups.removeAt(groups.lastIndex)
                }
                else -> if (!input.skipField(tag)) throw InvalidProtocolBufferException("Unexpected end-group tag")
            }
        }
        if (groups.isNotEmpty() && reachedEnd) throw InvalidProtocolBufferException("Unexpected end of group")
    }

    private fun base64(bytes: ByteString) = JsonObject(mapOf("base64" to JsonPrimitive(Base64.getEncoder().encodeToString(bytes.toByteArray()))))

    private fun mergeMessage(previous: JsonElement?, next: JsonElement, binding: ProtobufMessage): JsonElement {
        if (previous is JsonObject && next is JsonObject) {
            val merged = previous.toMutableMap()
            next.forEach { (key, value) ->
                val field = binding.fields.values.firstOrNull { it.name == key }
                val before = merged[key]
                val type = field?.type
                val declaration = type?.let(binding.schema::getType)
                merged[key] = when {
                    key == "@unknown" && value is JsonObject -> {
                        val extra = (before as? JsonObject)?.toMutableMap() ?: linkedMapOf()
                        value.forEach { (number, unknown) ->
                            val prior = extra[number]
                            extra[number] = if (prior == null) unknown
                            else JsonArray((if (prior is JsonArray) prior else listOf(prior)) +
                                (if (unknown is JsonArray) unknown else listOf(unknown)))
                        }
                        JsonObject(extra)
                    }
                    type?.isMap == true && value is JsonObject -> JsonObject((before as? JsonObject).orEmpty() + value)
                    field?.isRepeated == true && value is JsonArray -> JsonArray((before as? JsonArray).orEmpty() + value)
                    declaration is MessageType -> mergeMessage(before, value, ProtobufMessage(binding.schema, declaration))
                    else -> value
                }
                if (field?.isOneOf == true) {
                    binding.type.oneOfs.firstOrNull { group -> group.fields.any { it.name == key } }
                        ?.fields?.filter { it.name != key }?.forEach { merged.remove(it.name) }
                }
            }
            return JsonObject(merged)
        }
        return next
    }

    private fun unsigned(value: Long): JsonPrimitive = value.toULong().let {
        if (it <= 9_007_199_254_740_991uL) JsonPrimitive(it.toLong()) else JsonPrimitive(it.toString())
    }
    private fun signed(value: Long): JsonPrimitive =
        if (value in -9_007_199_254_740_991L..9_007_199_254_740_991L) JsonPrimitive(value) else JsonPrimitive(value.toString())
    private fun floating(value: Double): JsonPrimitive = if (value.isFinite()) JsonPrimitive(value) else JsonPrimitive(value.toString())

    companion object {
        private const val MAX_DEPTH = 12
    }
}
