/*
 * Copyright (c) 2022-2023.
 *
 * This file is part of Imposter.
 *
 * "Commons Clause" License Condition v1.0
 *
 * The Software is provided to you by the Licensor under the License, as
 * defined below, subject to the following condition.
 *
 * Without limiting other conditions in the License, the grant of rights
 * under the License will not include, and the License does not grant to
 * you, the right to Sell the Software.
 *
 * For purposes of the foregoing, "Sell" means practicing any or all of
 * the rights granted to you under the License to provide to third parties,
 * for a fee or other consideration (including without limitation fees for
 * hosting or consulting/support services related to the Software), a
 * product or service whose value derives, entirely or substantially, from
 * the functionality of the Software. Any license notice or attribution
 * required by the License must also include this Commons Clause License
 * Condition notice.
 *
 * Software: Imposter
 *
 * License: GNU Lesser General Public License version 3
 *
 * Licensor: Peter Cornish
 *
 * Imposter is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Imposter is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Imposter.  If not, see <https://www.gnu.org/licenses/>.
 */

package io.gatehill.imposter.plugin.soap.parser

import io.gatehill.imposter.plugin.soap.util.SchemaUtil
import io.gatehill.imposter.plugin.soap.util.SoapUtil
import io.gatehill.imposter.util.BodyQueryUtil
import org.apache.logging.log4j.LogManager
import org.apache.logging.log4j.Logger
import org.apache.xmlbeans.XmlBeans
import org.apache.xmlbeans.XmlOptions
import org.apache.xmlbeans.impl.xb.xsdschema.SchemaDocument
import org.jdom2.Document
import org.jdom2.Element
import org.jdom2.Namespace
import org.jdom2.input.SAXBuilder
import org.jdom2.output.XMLOutputter
import org.xml.sax.EntityResolver
import java.io.File
import javax.xml.namespace.QName

/**
 * @author Pete Cornish
 */
abstract class AbstractWsdlParser(
    private val wsdlFile: File,
    protected val document: Document,
    private val entityResolver: EntityResolver,
) : WsdlParser {
    protected val logger: Logger = LogManager.getLogger(this::class.java)

    override val schemaContext: SchemaContext by lazy {
        val schemas = discoverSchemas()
        val sts = SchemaUtil.compileSchemas(XmlBeans.getBuiltinTypeSystem(), entityResolver, schemas)
        SchemaContext(schemas, sts, entityResolver)
    }

    private val unionTypeSystem by lazy { XmlBeans.typeLoaderUnion(XmlBeans.getBuiltinTypeSystem(), schemaContext.sts) }

    private fun discoverSchemas(): Array<SchemaDocument> {
        val schemas = mutableListOf<SchemaDocument>()
        schemas += findEmbeddedTypesSchemas()

        // Discover schemas from imported WSDLs
        schemas += discoverImportedWsdlSchemas()

        // TODO consider only those referenced by 'xs:import' or 'xs:include'
        val xsds = wsdlFile.parentFile.listFiles { _, name -> name.endsWith(".xsd") }?.toList() ?: emptyList()
        schemas += xsds.map { schemaFile ->
            val options = XmlOptions()
                .setLoadLineNumbers()
                .setLoadMessageDigest()
                .setEntityResolver(entityResolver)

            SchemaDocument.Factory.parse(schemaFile, options)
        }

        logger.debug("Discovered {} schema(s) for WSDL: {}", schemas.size, wsdlFile)
        return schemas.toTypedArray()
    }

    private fun findEmbeddedTypesSchemas(): List<SchemaDocument> {
        val schemaNodes = findEmbeddedTypesSchemaNodes()
        if (schemaNodes.isEmpty()) {
            logger.info("No embedded types schema found")
            return emptyList()
        }
        return schemaNodes.map { inlineSchemaElement ->
            val allNamespacesInScope = inlineSchemaElement.namespacesInScope

            // mutate a clone of the inline schema element
            val clonedInlineSchema = inlineSchemaElement.clone()

            // add parent namespaces to the inline schema
            allNamespacesInScope.forEach { ns ->
                if (clonedInlineSchema.namespacePrefix != ns.prefix && clonedInlineSchema.additionalNamespaces.none { it.prefix == ns.prefix }) {
                    clonedInlineSchema.addNamespaceDeclaration(ns)
                }
            }

            val schemaXml = XMLOutputter().outputString(clonedInlineSchema)
            logger.trace("Embedded types schema: {}", schemaXml)
            return@map SchemaDocument.Factory.parse(schemaXml)
        }
    }

    /**
     * Discovers schemas from imported WSDLs (only one level deep).
     * Supports both WSDL 1.x and WSDL 2.0 import syntax.
     */
    private fun discoverImportedWsdlSchemas(): List<SchemaDocument> {
        val importedSchemas = mutableListOf<SchemaDocument>()

        val importElements = findWsdlImportElements()
        if (importElements.isEmpty()) {
            logger.debug("No WSDL imports found")
            return emptyList()
        }

        logger.debug("Found {} WSDL import(s)", importElements.size)

        importElements.forEach { importElement ->
            val location = importElement.getAttributeValue("location")
            if (location.isNullOrBlank()) {
                logger.warn("WSDL import element missing 'location' attribute, skipping")
                return@forEach
            }

            try {
                val importedWsdlFile = resolveImportedWsdlPath(location)
                if (!importedWsdlFile.exists() || !importedWsdlFile.isFile) {
                    logger.warn("Imported WSDL file not found: {}", importedWsdlFile.absolutePath)
                    return@forEach
                }

                logger.debug("Processing imported WSDL: {}", importedWsdlFile.absolutePath)

                // Parse the imported WSDL document
                val saxBuilder = SAXBuilder()
                val importedDocument = saxBuilder.build(importedWsdlFile)

                // Extract only embedded schemas from the imported WSDL
                // We don't recursively process imports from the imported WSDL (only one level)
                val importedSchemaNodes = findEmbeddedTypesSchemaNodesInDocument(importedDocument)

                importedSchemaNodes.forEach { schemaElement ->
                    val allNamespacesInScope = schemaElement.namespacesInScope
                    val clonedSchema = schemaElement.clone()

                    // Add parent namespaces to the schema
                    allNamespacesInScope.forEach { ns ->
                        if (clonedSchema.namespacePrefix != ns.prefix && clonedSchema.additionalNamespaces.none { it.prefix == ns.prefix }) {
                            clonedSchema.addNamespaceDeclaration(ns)
                        }
                    }

                    val schemaXml = XMLOutputter().outputString(clonedSchema)
                    logger.trace("Imported WSDL schema: {}", schemaXml)
                    importedSchemas.add(SchemaDocument.Factory.parse(schemaXml))
                }

                logger.debug("Extracted {} schema(s) from imported WSDL: {}", importedSchemaNodes.size, importedWsdlFile.name)
            } catch (e: Exception) {
                logger.error("Failed to process imported WSDL from location '{}': {}", location, e.message, e)
            }
        }

        return importedSchemas
    }

    /**
     * Resolves the path to an imported WSDL file relative to the current WSDL file.
     */
    private fun resolveImportedWsdlPath(location: String): File {
        return File(wsdlFile.parentFile, location).canonicalFile
    }

    /**
     * Finds WSDL import elements in the document.
     * Supports both WSDL 1.x (<wsdl:import>) and WSDL 2.0 (<import>).
     */
    protected abstract fun findWsdlImportElements(): List<Element>

    /**
     * Finds embedded schema elements in the given WSDL document.
     * This is used when processing imported WSDLs.
     */
    protected abstract fun findEmbeddedTypesSchemaNodesInDocument(doc: Document): List<Element>

    protected abstract fun findEmbeddedTypesSchemaNodes(): List<Element>

    protected abstract fun resolveTargetNamespace(): String?

    protected fun selectSingleNodeWithName(context: Any, expressionTemplate: String, name: String): Element? {
        return selectSingleNode(context, String.format(expressionTemplate, name))
            ?: name.takeIf { it.contains(":") }?.let {
                selectSingleNode(context, String.format(expressionTemplate, SoapUtil.getLocalPart(name)))
            }
    }

    protected fun selectNodes(context: Any, expression: String): List<Element> =
        BodyQueryUtil.selectNodes(context, expression, xPathNamespaces)

    protected fun selectSingleNode(context: Any, expression: String): Element? =
        BodyQueryUtil.selectSingleNode(context, expression, xPathNamespaces)

    protected abstract val xPathNamespaces: List<Namespace>

    /**
     * Attempt to resolve the element with the given, optionally qualified, name
     * from within the XSD.
     */
    protected fun resolveElementFromXsd(elementQName: QName): QName? {
        var matchingElement = schemaContext.sts.findElement(elementQName)?.name
            ?: return null

        if (matchingElement.prefix.isNullOrBlank()) {
            val prefix = if (matchingElement.namespaceURI == SoapUtil.NS_XML_SCHEMA) {
                "xs"
            } else {
                // TODO consider prefix clashes - generate unique prefix?
                elementQName.prefix
            }
            matchingElement = QName(matchingElement.namespaceURI, matchingElement.localPart, prefix)
        }

        logger.trace("Resolved element name {} to: {}", elementQName, matchingElement)
        return matchingElement
    }

    /**
     * Attempt to resolve the type with the given, optionally qualified, name
     * from within the XSD.
     */
    protected fun resolveTypeFromXsd(typeQName: QName): QName? {
        var matchingType = unionTypeSystem.findType(typeQName)?.name
            ?: return null

        if (matchingType.prefix.isNullOrBlank()) {
            val prefix = if (matchingType.namespaceURI == SoapUtil.NS_XML_SCHEMA) {
                "xs"
            } else {
                // TODO consider prefix clashes - generate unique prefix?
                typeQName.prefix
            }
            matchingType = QName(matchingType.namespaceURI, matchingType.localPart, prefix)
        }

        logger.trace("Resolved type name {} to qualified type: {}", typeQName, matchingType)
        return matchingType
    }

    protected open fun getAttributeValueAsQName(element: Element, attributeName: String): QName? {
        val attr = element.getAttribute(attributeName)
            ?: return null

        val attrValue = attr.value
            ?: return null

        val valueParts = attrValue.split(':')
        if (valueParts.size == 1) {
            val tns = resolveTargetNamespace()
            if (tns != null) {
                return QName(tns, valueParts[0]);
            }
            // unqualified name
            return QName(valueParts[0])
        } else {
            val prefix = valueParts[0]
            val localName = valueParts[1]
            val ns = attr.namespacesInScope.find { it.prefix == prefix }?.uri
                ?: throw IllegalStateException("No namespace in scope with prefix '$prefix' for attribute '$attributeName' in element: $element")

            return QName(ns, localName, prefix)
        }
    }
}
