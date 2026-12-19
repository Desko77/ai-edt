/**
 * AI-EDT - 1C AI tools for EDT
 * Copyright (C) 2026 Desko77 (https://github.com/Desko77)
 * Licensed under AGPL-3.0-or-later
 */
package ru.aiedt.mcp.server.toolkit.ops;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IContainer;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.Path;
import org.eclipse.emf.common.util.EList;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.AbstractBmTask;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.core.platform.IBmModelManager;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;

import ru.aiedt.mcp.server.Activator;
import ru.aiedt.mcp.server.wire.JsonUtils;
import ru.aiedt.mcp.server.wire.ToolResult;
import ru.aiedt.mcp.server.support.BmDefinedTypeHelper;
import ru.aiedt.mcp.server.support.BmObjectHelper;
import ru.aiedt.mcp.server.support.ErrorTags;
import ru.aiedt.mcp.server.support.MetadataGuards;
import ru.aiedt.mcp.server.support.MetadataTypeCatalog;
import ru.aiedt.mcp.server.support.ProjectResolver;

/**
 * HTTP and Web (SOAP) service operations extracted from {@link EditMetadataTool} as the seventh cluster
 * of the god-class split (Inc4). Composite service creation (create_http_service,
 * create_web_service) builds the root object + URL template / operation + handler stub end-to-end via a
 * direct {@link AbstractBmTask}; the incremental ops (add/remove url_template, url_template_method,
 * web_service_operation, operation_parameter) go through {@link BmObjectHelper#executeWriteOnObject}.
 * <p>
 * The cluster ships its own reflection helpers ({@link #applyHttpMethodValue},
 * {@link #applyOptionalBoolean}, {@link #applyOptionalInteger}, XDTO {@link #parseQNameArg} /
 * {@link #resolveTransferDirection}), the {@link #VALID_HTTP_METHODS} vocabulary, and the BSL
 * module-stub builders / writers for HTTP and Web services - all used nowhere else. The generic
 * {@code applyOptionalString} and the validation/format helpers ({@code requireNonEmpty},
 * {@code formatResult}, {@code findSingleArgSetter}) live on {@link EditMetadataTool} and are called
 * statically from here.
 */
final class ServiceOps
{
    private static final String XSD_NS = "http://www.w3.org/2001/XMLSchema"; //$NON-NLS-1$

    /** The local name of the XSD type a web-service operation returns when none is named. */
    private static final String DEFAULT_RETURNING_VALUE_TYPE = "string"; //$NON-NLS-1$

    /**
     * Checks the form of a URL template before it is written. The platform addresses a template
     * from the root of the service, so a template must start with a slash.
     *
     * @param template the template value
     * @return the refusal sentence, or {@code null} when the template starts with a slash
     */
    static String urlTemplateRefusal(String template)
    {
        if (template != null && template.startsWith("/")) //$NON-NLS-1$
        {
            return null;
        }
        return "A URL template must start with '/', for example '/items/{id}' (got '" + template //$NON-NLS-1$
            + "'). Nothing was created."; //$NON-NLS-1$
    }

    String opAddUrlTemplate(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String ownerFqn = JsonUtils.extractStringArgument(params, "ownerFqn"); //$NON-NLS-1$
        String name = JsonUtils.extractStringArgument(params, "name"); //$NON-NLS-1$
        final String synonym = JsonUtils.extractStringArgument(params, "synonym"); //$NON-NLS-1$
        // urlTemplate is the canonical param (shared with create_http_service);
        // template is the legacy alias for older call sites. Accept both, with
        // urlTemplate taking precedence when both are supplied.
        String templateArg = JsonUtils.extractStringArgument(params, "urlTemplate"); //$NON-NLS-1$
        if (templateArg == null || templateArg.isEmpty())
        {
            templateArg = JsonUtils.extractStringArgument(params, "template"); //$NON-NLS-1$
        }
        // Effectively final for capture inside the BM write lambda below.
        final String template = templateArg;
        boolean dryRun = JsonUtils.extractBooleanArgument(params, "dryRun", false); //$NON-NLS-1$

        String err = EditMetadataTool.requireNonEmpty(projectName, "projectName") //$NON-NLS-1$
            + EditMetadataTool.requireNonEmpty(ownerFqn, "ownerFqn") //$NON-NLS-1$
            + EditMetadataTool.requireNonEmpty(name, "name") //$NON-NLS-1$
            + EditMetadataTool.requireNonEmpty(template, "template (or urlTemplate)"); //$NON-NLS-1$
        if (!err.isEmpty())
        {
            return ToolResult.error(err.trim()).toJson();
        }
        String templateRefusal = urlTemplateRefusal(template);
        if (templateRefusal != null)
        {
            return ToolResult.error(templateRefusal).put("urlTemplate", template).toJson(); //$NON-NLS-1$
        }
        IProject project = ProjectResolver.resolve(projectName);
        if (project == null)
        {
            return ProjectResolver.notFound(projectName).toJson();
        }
        final IV8Project v8Project = BmObjectHelper.v8ProjectOf(project);
        final String[] defaultsLost = { null };
        final EditMetadataTool.SynonymResult[] synOut = { null };
        BmObjectHelper.Result r = BmObjectHelper.executeWriteOnObject(project, ownerFqn, dryRun,
            (tx, owner) -> {
                String ecName = owner.eClass().getName();
                // Cover both EDT camelCase variants: HTTPService and HttpService.
                if (!"HTTPService".equals(ecName) && !"HttpService".equals(ecName)) //$NON-NLS-1$ //$NON-NLS-2$
                {
                    throw new RuntimeException("Unsupported owner type '" + ecName //$NON-NLS-1$
                        + "' is not an HTTPService. add_url_template only applies to " //$NON-NLS-1$
                        + "HTTP service objects."); //$NON-NLS-1$
                }
                @SuppressWarnings("unchecked")
                EList<MdObject> templates = (EList<MdObject>) owner.getClass()
                    .getMethod("getUrlTemplates").invoke(owner); //$NON-NLS-1$
                if (templates == null)
                {
                    throw new RuntimeException("HTTPService.getUrlTemplates() returned null"); //$NON-NLS-1$
                }
                if (BmObjectHelper.findByName(templates, name) != null)
                {
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("name", name); //$NON-NLS-1$
                    data.put("ownerFqn", ownerFqn); //$NON-NLS-1$
                    data.put("kind", "urlTemplate"); //$NON-NLS-1$ //$NON-NLS-2$
                    throw new MetadataGuards.BlockedGuardException(MetadataGuards.Verdict.block(
                        "URL template already exists: " + name, //$NON-NLS-1$
                        "Use a different name or addUrlTemplateMethod to extend the existing template.", //$NON-NLS-1$
                        new MetadataGuards.ErrorTag(ErrorTags.ALREADY_EXISTS.wire(), data)));
                }
                // EDT 2026.1: HTTPService.UrlTemplate is just URLTemplate (no
                // owner-prefixed factory method exists).
                MdObject newTemplate = BmObjectHelper.createChildObject("URLTemplate", v8Project, //$NON-NLS-1$
                    lost -> defaultsLost[0] = lost);
                if (newTemplate == null)
                {
                    throw new RuntimeException("Cannot create URL template: " //$NON-NLS-1$
                        + "MdClassFactory.createURLTemplate() and MdClassPackage " //$NON-NLS-1$
                        + "lookup both unavailable on this EDT runtime."); //$NON-NLS-1$
                }
                newTemplate.setName(name);
                synOut[0] = EditMetadataTool.applyMdObjectSynonym(newTemplate, synonym, name, project);
                EditMetadataTool.applyOptionalString(newTemplate, "setTemplate", template); //$NON-NLS-1$
                templates.add(newTemplate);
                return name + " (" + template + ")"; //$NON-NLS-1$ //$NON-NLS-2$
            });
        if (defaultsLost[0] != null)
        {
            r.tags.put("defaultsWarning", defaultsLost[0]); //$NON-NLS-1$
        }
        EditMetadataTool.addSynonymTags(r, synOut[0]);
        return EditMetadataTool.formatResult(r, "add_url_template"); //$NON-NLS-1$
    }

    String opAddUrlTemplateMethod(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String ownerFqn = JsonUtils.extractStringArgument(params, "ownerFqn"); //$NON-NLS-1$
        String templateName = JsonUtils.extractStringArgument(params, "templateName"); //$NON-NLS-1$
        String name = JsonUtils.extractStringArgument(params, "name"); //$NON-NLS-1$
        final String synonym = JsonUtils.extractStringArgument(params, "synonym"); //$NON-NLS-1$
        String httpMethod = JsonUtils.extractStringArgument(params, "httpMethod"); //$NON-NLS-1$
        String handlerParam = JsonUtils.extractStringArgument(params, "handler"); //$NON-NLS-1$
        boolean dryRun = JsonUtils.extractBooleanArgument(params, "dryRun", false); //$NON-NLS-1$
        boolean withHandlerStub = JsonUtils.extractBooleanArgument(params, "withHandlerStub", false); //$NON-NLS-1$

        String err = EditMetadataTool.requireNonEmpty(projectName, "projectName") //$NON-NLS-1$
            + EditMetadataTool.requireNonEmpty(ownerFqn, "ownerFqn") //$NON-NLS-1$
            + EditMetadataTool.requireNonEmpty(templateName, "templateName") //$NON-NLS-1$
            + EditMetadataTool.requireNonEmpty(name, "name"); //$NON-NLS-1$
        if (!err.isEmpty())
        {
            return ToolResult.error(err.trim()).toJson();
        }
        if (httpMethod == null || httpMethod.isEmpty())
        {
            httpMethod = "GET"; //$NON-NLS-1$
        }
        if (!VALID_HTTP_METHODS.contains(httpMethod))
        {
            return ToolResult.error("Invalid httpMethod '" + httpMethod //$NON-NLS-1$
                + "'. Allowed (case-sensitive): " //$NON-NLS-1$
                + String.join(", ", VALID_HTTP_METHODS)).toJson(); //$NON-NLS-1$
        }
        final String resolvedHandler = (handlerParam != null && !handlerParam.isEmpty())
            ? handlerParam
            : templateName + name;
        final String httpMethodFinal = httpMethod;
        IProject project = ProjectResolver.resolve(projectName);
        if (project == null)
        {
            return ProjectResolver.notFound(projectName).toJson();
        }
        final IV8Project v8Project = BmObjectHelper.v8ProjectOf(project);
        final String[] defaultsLost = { null };
        final EditMetadataTool.SynonymResult[] synOut = { null };
        BmObjectHelper.Result r = BmObjectHelper.executeWriteOnObject(project, ownerFqn, dryRun,
            (tx, owner) -> {
                String ecName2 = owner.eClass().getName();
                if (!"HTTPService".equals(ecName2) && !"HttpService".equals(ecName2)) //$NON-NLS-1$ //$NON-NLS-2$
                {
                    throw new RuntimeException("Unsupported owner type '" + ecName2 //$NON-NLS-1$
                        + "' is not an HTTPService."); //$NON-NLS-1$
                }
                @SuppressWarnings("unchecked")
                EList<MdObject> templates = (EList<MdObject>) owner.getClass()
                    .getMethod("getUrlTemplates").invoke(owner); //$NON-NLS-1$
                MdObject template = BmObjectHelper.findByName(templates, templateName);
                if (template == null)
                {
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("templateName", templateName); //$NON-NLS-1$
                    data.put("ownerFqn", ownerFqn); //$NON-NLS-1$
                    throw new MetadataGuards.BlockedGuardException(MetadataGuards.Verdict.block(
                        "URL template not found: " + templateName, //$NON-NLS-1$
                        "Add the template via add_url_template first.", //$NON-NLS-1$
                        new MetadataGuards.ErrorTag(ErrorTags.NOT_FOUND.wire(), data)));
                }
                @SuppressWarnings("unchecked")
                EList<MdObject> methods = (EList<MdObject>) template.getClass()
                    .getMethod("getMethods").invoke(template); //$NON-NLS-1$
                if (BmObjectHelper.findByName(methods, name) != null)
                {
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("name", name); //$NON-NLS-1$
                    data.put("templateName", templateName); //$NON-NLS-1$
                    throw new MetadataGuards.BlockedGuardException(MetadataGuards.Verdict.block(
                        "URL template method already exists: " + name, //$NON-NLS-1$
                        "Pick a different name or remove the existing method first.", //$NON-NLS-1$
                        new MetadataGuards.ErrorTag(ErrorTags.ALREADY_EXISTS.wire(), data)));
                }
                // EDT 2026.1: HTTPService URLTemplate.Method is plain Method
                // (createMethod()), no HTTPService-prefixed factory method.
                MdObject method = BmObjectHelper.createChildObject("Method", v8Project, //$NON-NLS-1$
                    lost -> defaultsLost[0] = lost);
                if (method == null)
                {
                    throw new RuntimeException("Cannot create HTTP service method: " //$NON-NLS-1$
                        + "MdClassFactory.createMethod() and MdClassPackage " //$NON-NLS-1$
                        + "lookup both unavailable on this EDT runtime."); //$NON-NLS-1$
                }
                method.setName(name);
                synOut[0] = EditMetadataTool.applyMdObjectSynonym(method, synonym, name, project);
                EditMetadataTool.applyOptionalString(method, "setHandler", resolvedHandler); //$NON-NLS-1$
                applyHttpMethodValue(method, httpMethodFinal);
                methods.add(method);
                return name + " (" + httpMethodFinal + " -> " + resolvedHandler + ")"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            });
        if (r.ok)
        {
            r.tags.put("handler", resolvedHandler); //$NON-NLS-1$
            r.tags.put("httpMethod", httpMethodFinal); //$NON-NLS-1$
            if (withHandlerStub && !dryRun)
            {
                String serviceName = ownerFqn.startsWith("HTTPService.") //$NON-NLS-1$
                    ? ownerFqn.substring("HTTPService.".length()) : null; //$NON-NLS-1$
                if (serviceName != null && !serviceName.isEmpty())
                {
                    try
                    {
                        String stubPath = appendHandlerStubIfMissing(
                            project, serviceName, resolvedHandler);
                        Map<String, Object> stubInfo = new LinkedHashMap<>();
                        stubInfo.put("module", stubPath); //$NON-NLS-1$
                        stubInfo.put("handler", resolvedHandler); //$NON-NLS-1$
                        r.tags.put("handlerStub", stubInfo); //$NON-NLS-1$
                    }
                    catch (Exception stubEx)
                    {
                        Map<String, Object> stubErr = new LinkedHashMap<>();
                        stubErr.put("error", stubEx.getMessage()); //$NON-NLS-1$
                        stubErr.put("hint", //$NON-NLS-1$
                            "Insert manually via write_module_source. Standard signature: " //$NON-NLS-1$
                                + "Функция " + resolvedHandler //$NON-NLS-1$
                                + "(Запрос) Возврат Новый HTTPСервисОтвет(200); КонецФункции"); //$NON-NLS-1$
                        r.tags.put("handlerStubFailed", stubErr); //$NON-NLS-1$
                    }
                }
            }
            else
            {
                r.tags.put("hint", //$NON-NLS-1$
                    "Insert the handler procedure into the HTTP service module via " //$NON-NLS-1$
                        + "write_module_source, or re-run with withHandlerStub=true. " //$NON-NLS-1$
                        + "Standard signature: " //$NON-NLS-1$
                        + "Функция " + resolvedHandler + "(Запрос) Возврат Новый HTTPСервисОтвет(200); КонецФункции"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        if (defaultsLost[0] != null)
        {
            r.tags.put("defaultsWarning", defaultsLost[0]); //$NON-NLS-1$
        }
        EditMetadataTool.addSynonymTags(r, synOut[0]);
        return EditMetadataTool.formatResult(r, "add_url_template_method"); //$NON-NLS-1$
    }

    String opRemoveUrlTemplate(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String ownerFqn = JsonUtils.extractStringArgument(params, "ownerFqn"); //$NON-NLS-1$
        String name = JsonUtils.extractStringArgument(params, "name"); //$NON-NLS-1$
        boolean dryRun = JsonUtils.extractBooleanArgument(params, "dryRun", false); //$NON-NLS-1$

        String err = EditMetadataTool.requireNonEmpty(projectName, "projectName") //$NON-NLS-1$
            + EditMetadataTool.requireNonEmpty(ownerFqn, "ownerFqn") //$NON-NLS-1$
            + EditMetadataTool.requireNonEmpty(name, "name"); //$NON-NLS-1$
        if (!err.isEmpty())
        {
            return ToolResult.error(err.trim()).toJson();
        }
        IProject project = ProjectResolver.resolve(projectName);
        if (project == null)
        {
            return ProjectResolver.notFound(projectName).toJson();
        }
        BmObjectHelper.Result r = BmObjectHelper.executeWriteOnObject(project, ownerFqn, dryRun,
            (tx, owner) -> {
                String ecName = owner.eClass().getName();
                if (!"HTTPService".equals(ecName) && !"HttpService".equals(ecName)) //$NON-NLS-1$ //$NON-NLS-2$
                {
                    throw new RuntimeException("Unsupported owner type '" + ecName //$NON-NLS-1$
                        + "' is not an HTTPService."); //$NON-NLS-1$
                }
                @SuppressWarnings("unchecked")
                EList<MdObject> templates = (EList<MdObject>) owner.getClass()
                    .getMethod("getUrlTemplates").invoke(owner); //$NON-NLS-1$
                MdObject target = BmObjectHelper.findByName(templates, name);
                if (target == null)
                {
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("name", name); //$NON-NLS-1$
                    data.put("ownerFqn", ownerFqn); //$NON-NLS-1$
                    throw new MetadataGuards.BlockedGuardException(MetadataGuards.Verdict.block(
                        "URL template not found: " + name, //$NON-NLS-1$
                        "Check the template name. Use add_url_template to create one.", //$NON-NLS-1$
                        new MetadataGuards.ErrorTag(ErrorTags.NOT_FOUND.wire(), data)));
                }
                templates.remove(target);
                return name;
            });
        return EditMetadataTool.formatResult(r, "remove_url_template"); //$NON-NLS-1$
    }

    String opRemoveUrlTemplateMethod(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String ownerFqn = JsonUtils.extractStringArgument(params, "ownerFqn"); //$NON-NLS-1$
        String templateName = JsonUtils.extractStringArgument(params, "templateName"); //$NON-NLS-1$
        String name = JsonUtils.extractStringArgument(params, "name"); //$NON-NLS-1$
        boolean dryRun = JsonUtils.extractBooleanArgument(params, "dryRun", false); //$NON-NLS-1$

        String err = EditMetadataTool.requireNonEmpty(projectName, "projectName") //$NON-NLS-1$
            + EditMetadataTool.requireNonEmpty(ownerFqn, "ownerFqn") //$NON-NLS-1$
            + EditMetadataTool.requireNonEmpty(templateName, "templateName") //$NON-NLS-1$
            + EditMetadataTool.requireNonEmpty(name, "name"); //$NON-NLS-1$
        if (!err.isEmpty())
        {
            return ToolResult.error(err.trim()).toJson();
        }
        IProject project = ProjectResolver.resolve(projectName);
        if (project == null)
        {
            return ProjectResolver.notFound(projectName).toJson();
        }
        BmObjectHelper.Result r = BmObjectHelper.executeWriteOnObject(project, ownerFqn, dryRun,
            (tx, owner) -> {
                String ecName = owner.eClass().getName();
                if (!"HTTPService".equals(ecName) && !"HttpService".equals(ecName)) //$NON-NLS-1$ //$NON-NLS-2$
                {
                    throw new RuntimeException("Unsupported owner type '" + ecName //$NON-NLS-1$
                        + "' is not an HTTPService."); //$NON-NLS-1$
                }
                @SuppressWarnings("unchecked")
                EList<MdObject> templates = (EList<MdObject>) owner.getClass()
                    .getMethod("getUrlTemplates").invoke(owner); //$NON-NLS-1$
                MdObject template = BmObjectHelper.findByName(templates, templateName);
                if (template == null)
                {
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("templateName", templateName); //$NON-NLS-1$
                    data.put("ownerFqn", ownerFqn); //$NON-NLS-1$
                    throw new MetadataGuards.BlockedGuardException(MetadataGuards.Verdict.block(
                        "URL template not found: " + templateName, //$NON-NLS-1$
                        "Check templateName.", //$NON-NLS-1$
                        new MetadataGuards.ErrorTag(ErrorTags.NOT_FOUND.wire(), data)));
                }
                @SuppressWarnings("unchecked")
                EList<MdObject> methods = (EList<MdObject>) template.getClass()
                    .getMethod("getMethods").invoke(template); //$NON-NLS-1$
                MdObject target = BmObjectHelper.findByName(methods, name);
                if (target == null)
                {
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("name", name); //$NON-NLS-1$
                    data.put("templateName", templateName); //$NON-NLS-1$
                    throw new MetadataGuards.BlockedGuardException(MetadataGuards.Verdict.block(
                        "URL template method not found: " + name, //$NON-NLS-1$
                        "Check the method name.", //$NON-NLS-1$
                        new MetadataGuards.ErrorTag(ErrorTags.NOT_FOUND.wire(), data)));
                }
                methods.remove(target);
                return name;
            });
        return EditMetadataTool.formatResult(r, "remove_url_template_method"); //$NON-NLS-1$
    }

    String opCreateWebService(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String name = JsonUtils.extractStringArgument(params, "name"); //$NON-NLS-1$
        String namespace = JsonUtils.extractStringArgument(params, "namespace"); //$NON-NLS-1$
        String synonym = JsonUtils.extractStringArgument(params, "synonym"); //$NON-NLS-1$
        boolean dryRun = JsonUtils.extractBooleanArgument(params, "dryRun", false); //$NON-NLS-1$

        String err = EditMetadataTool.requireNonEmpty(projectName, "projectName") //$NON-NLS-1$
            + EditMetadataTool.requireNonEmpty(name, "name") //$NON-NLS-1$
            + EditMetadataTool.requireNonEmpty(namespace, "namespace"); //$NON-NLS-1$
        if (!err.isEmpty())
        {
            return ToolResult.error(err.trim()
                + " (namespace is a valid XML URI like http://example.com/<service>)").toJson(); //$NON-NLS-1$
        }
        IProject project = ProjectResolver.resolve(projectName);
        if (project == null)
        {
            return ProjectResolver.notFound(projectName).toJson();
        }
        IConfigurationProvider configProvider = Activator.getDefault().getConfigurationProvider();
        Configuration config = configProvider != null ? configProvider.getConfiguration(project) : null;
        if (config == null)
        {
            return ToolResult.error("Configuration not available for project: " + projectName) //$NON-NLS-1$
                .toJson();
        }

        String operationName = JsonUtils.extractStringArgument(params, "operationName"); //$NON-NLS-1$
        if (operationName == null || operationName.isEmpty())
        {
            operationName = "Default"; //$NON-NLS-1$
        }
        String handlerParam = JsonUtils.extractStringArgument(params, "handler"); //$NON-NLS-1$
        final String handler = (handlerParam != null && !handlerParam.isEmpty())
            ? handlerParam : operationName;
        Boolean transactional = JsonUtils.extractBooleanArgumentNullable(params, "transactional"); //$NON-NLS-1$
        boolean createModule = JsonUtils.extractBooleanArgument(params, "createModule", true); //$NON-NLS-1$
        boolean withHandlerStub = JsonUtils.extractBooleanArgument(params, "withHandlerStub", true); //$NON-NLS-1$

        MdObject alreadyThere = MetadataTypeCatalog.findObject(config, "WebService", name); //$NON-NLS-1$
        if (alreadyThere != null && !dryRun)
        {
            Map<String, Object> asked = new LinkedHashMap<>();
            asked.put("getNamespace|getURL", namespace); //$NON-NLS-1$
            if (transactional != null)
            {
                asked.put("getTransactional", transactional); //$NON-NLS-1$
            }
            Map<String, String> children = new LinkedHashMap<>();
            String namedOperation = JsonUtils.extractStringArgument(params, "operationName"); //$NON-NLS-1$
            if (namedOperation != null && !namedOperation.isEmpty())
            {
                children.put("getOperations", namedOperation); //$NON-NLS-1$
            }
            String body = createModule ? (withHandlerStub ? buildWebServiceModuleStub(handler) : "") : null; //$NON-NLS-1$
            return completeExistingService(project, "WebService", name, alreadyThere, asked, //$NON-NLS-1$
                children, "WebServices", body); //$NON-NLS-1$
        }

        IBmModelManager bmModelManager = Activator.getDefault().getBmModelManager();
        IBmModel bmModel = bmModelManager != null ? bmModelManager.getModel(project) : null;
        if (bmModel == null)
        {
            return ToolResult.error("BM model not available").toJson(); //$NON-NLS-1$
        }

        final String fNamespace = namespace;
        final String fOperationName = operationName;
        final Boolean fTransactional = transactional;

        final IV8Project v8Project = BmObjectHelper.v8ProjectOf(project);
        final String[] defaultsLost = { null };
        // The operation this call starts the service with carries a return value type like any
        // other: the platform refuses to load a service whose operation returns nothing.
        final boolean[] initRetApplied = { false };
        final List<String> initRetWarn = new ArrayList<>();
        final EditMetadataTool.SynonymResult[] serviceSynOut = { null };
        final EditMetadataTool.SynonymResult[] operationSynOut = { null };
        StringBuilder finalErr = new StringBuilder();
        try
        {
            bmModel.getGlobalContext().execute(
                (IBmTask) new AbstractBmTask<Void>("edit_metadata.createWebService") //$NON-NLS-1$
            {
                @Override
                public Void execute(IBmTransaction tx, IProgressMonitor pm)
                {
                    MdObject service = BmObjectHelper.createChildObject("WebService", v8Project, //$NON-NLS-1$
                        lost -> defaultsLost[0] = lost);
                    if (service == null)
                    {
                        finalErr.append("Cannot create WebService - " //$NON-NLS-1$
                            + "MdClassFactory.createWebService() and MdClassPackage " //$NON-NLS-1$
                            + "lookup both unavailable on this EDT runtime."); //$NON-NLS-1$
                        return null;
                    }
                    service.setName(name);
                    serviceSynOut[0] = EditMetadataTool.applyMdObjectSynonym(service, synonym, name,
                        project);
                    EditMetadataTool.applyOptionalString(service, "setNamespace", fNamespace); //$NON-NLS-1$
                    // Some EDT builds expose the property as URL instead of Namespace.
                    EditMetadataTool.applyOptionalString(service, "setURL", fNamespace); //$NON-NLS-1$
                    if (!BmObjectHelper.addToConfiguration(config, service))
                    {
                        finalErr.append("Created WebService but failed to attach it to the " //$NON-NLS-1$
                            + "configuration. Configuration may not expose the webServices " //$NON-NLS-1$
                            + "collection on this EDT runtime."); //$NON-NLS-1$
                        return null;
                    }
                    // Operation
                    try
                    {
                        @SuppressWarnings("unchecked")
                        EList<MdObject> ops = (EList<MdObject>) service.getClass()
                            .getMethod("getOperations").invoke(service); //$NON-NLS-1$
                        MdObject op = BmObjectHelper.createChildObject("WebServiceOperation", v8Project, //$NON-NLS-1$
                            lost -> defaultsLost[0] = lost);
                        if (op == null)
                        {
                            // Older EDT may use shorter type name; fall back to it.
                            op = BmObjectHelper.createChildObject("Operation", v8Project, //$NON-NLS-1$
                                lost -> defaultsLost[0] = lost);
                        }
                        if (op == null)
                        {
                            finalErr.append("Cannot create WebServiceOperation - factory unavailable."); //$NON-NLS-1$
                            return null;
                        }
                        op.setName(fOperationName);
                        operationSynOut[0] = EditMetadataTool.applyMdObjectSynonym(op, null,
                            fOperationName, project);
                        EditMetadataTool.applyOptionalString(op, "setProcedureName", handler); //$NON-NLS-1$
                        if (fTransactional != null)
                        {
                            applyOptionalBoolean(op, "setTransactional", fTransactional); //$NON-NLS-1$
                        }
                        applyReturningValueType(op, resolveReturningValueType(null, null),
                            initRetApplied, initRetWarn);
                        ops.add(op);
                    }
                    catch (Exception nestedEx)
                    {
                        finalErr.append("Failed to attach Operation to WebService: " //$NON-NLS-1$
                            + nestedEx.getMessage());
                        return null;
                    }
                    String fqn = "WebService." + name; //$NON-NLS-1$
                    tx.attachTopObject((IBmObject) service, fqn);
                    if (dryRun)
                    {
                        throw new RuntimeException("__DRY_RUN__"); //$NON-NLS-1$
                    }
                    return null;
                }
            });
        }
        catch (Exception e)
        {
            String causeMsg = e.getCause() != null ? e.getCause().getMessage() : e.getMessage();
            if (!"__DRY_RUN__".equals(causeMsg)) //$NON-NLS-1$
            {
                return ToolResult.error("create_web_service failed: " + causeMsg).toJson(); //$NON-NLS-1$
            }
        }
        if (finalErr.length() > 0)
        {
            return ToolResult.error(finalErr.toString()).toJson();
        }

        Map<String, Object> moduleInfo = new LinkedHashMap<>();
        if (!dryRun && createModule)
        {
            try
            {
                String moduleBody = withHandlerStub
                    ? buildWebServiceModuleStub(handler)
                    : ""; //$NON-NLS-1$
                String modulePath = writeServiceModule(project, "WebServices", name, moduleBody); //$NON-NLS-1$
                if (modulePath == null)
                {
                    moduleInfo.put("leftAlone", //$NON-NLS-1$
                        "a module with code in it was already there and was not rewritten"); //$NON-NLS-1$
                }
                else
                {
                    moduleInfo.put("path", modulePath); //$NON-NLS-1$
                    moduleInfo.put("handlerStub", withHandlerStub); //$NON-NLS-1$
                }
            }
            catch (CoreException moduleEx)
            {
                return ToolResult
                    .error("create_web_service put WebService." + name //$NON-NLS-1$
                        + " into the configuration and could not write its module: " //$NON-NLS-1$
                        + moduleEx.getMessage() + ". Call create_web_service again with the same " //$NON-NLS-1$
                        + "arguments to finish it, or write the module with write_module_source.") //$NON-NLS-1$
                    .put("fqn", "WebService." + name) //$NON-NLS-1$ //$NON-NLS-2$
                    .put("cause", "module_write_failed") //$NON-NLS-1$ //$NON-NLS-2$
                    .toJson();
            }
        }

        ToolResult result = ToolResult.success()
            .put("operation", "create_web_service") //$NON-NLS-1$ //$NON-NLS-2$
            .put("name", name) //$NON-NLS-1$
            .put("fqn", "WebService." + name) //$NON-NLS-1$ //$NON-NLS-2$
            .put("namespace", namespace) //$NON-NLS-1$
            .put("operation_name", operationName) //$NON-NLS-1$
            .put("handler", handler) //$NON-NLS-1$
            .put("dryRun", dryRun); //$NON-NLS-1$
        EditMetadataTool.putSynonymTags(result, serviceSynOut[0]);
        if (operationSynOut[0] != null && operationSynOut[0].applied)
        {
            result.put("operationSynonym", operationSynOut[0].value); //$NON-NLS-1$
            if (operationSynOut[0].source != null)
            {
                result.put("operationSynonymSource", operationSynOut[0].source); //$NON-NLS-1$
            }
        }
        if (defaultsLost[0] != null)
        {
            result.put("defaultsWarning", defaultsLost[0]); //$NON-NLS-1$
        }
        if (!moduleInfo.isEmpty())
        {
            result.put("module", moduleInfo); //$NON-NLS-1$
        }
        Map<String, Object> rv = new LinkedHashMap<>();
        rv.put("applied", initRetApplied[0]); //$NON-NLS-1$
        rv.put("nsUri", XSD_NS); //$NON-NLS-1$
        rv.put("localName", DEFAULT_RETURNING_VALUE_TYPE); //$NON-NLS-1$
        result.put("returningValueType", rv); //$NON-NLS-1$
        if (!initRetWarn.isEmpty())
        {
            result.put("returningValueTypeWarnings", initRetWarn); //$NON-NLS-1$
        }
        result.put("hint", //$NON-NLS-1$
            "Handler stub returns empty string. Edit it via write_module_source " //$NON-NLS-1$
                + "with objectName=WebService." + name + " moduleType=Module. " //$NON-NLS-1$ //$NON-NLS-2$
                + "The operation returns the XSD string type; " //$NON-NLS-1$
                + "add_web_service_operation with returningValueType gives it another one."); //$NON-NLS-1$
        return result.toJson();
    }

    String opAddWebServiceOperation(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String ownerFqn = JsonUtils.extractStringArgument(params, "ownerFqn"); //$NON-NLS-1$
        String name = JsonUtils.extractStringArgument(params, "name"); //$NON-NLS-1$
        final String synonym = JsonUtils.extractStringArgument(params, "synonym"); //$NON-NLS-1$
        String handlerParam = JsonUtils.extractStringArgument(params, "handler"); //$NON-NLS-1$
        Boolean transactional = JsonUtils.extractBooleanArgumentNullable(params, "transactional"); //$NON-NLS-1$
        boolean dryRun = JsonUtils.extractBooleanArgument(params, "dryRun", false); //$NON-NLS-1$
        boolean withHandlerStub = JsonUtils.extractBooleanArgument(params, "withHandlerStub", false); //$NON-NLS-1$
        String returningValueType = JsonUtils.extractStringArgument(params, "returningValueType"); //$NON-NLS-1$
        String returningValueTypeNs = JsonUtils.extractStringArgument(params, "returningValueTypeNs"); //$NON-NLS-1$

        String err = EditMetadataTool.requireNonEmpty(projectName, "projectName") //$NON-NLS-1$
            + EditMetadataTool.requireNonEmpty(ownerFqn, "ownerFqn") //$NON-NLS-1$
            + EditMetadataTool.requireNonEmpty(name, "name"); //$NON-NLS-1$
        if (!err.isEmpty())
        {
            return ToolResult.error(err.trim()).toJson();
        }
        final String resolvedHandler = (handlerParam != null && !handlerParam.isEmpty())
            ? handlerParam : name;
        final Boolean fTransactional = transactional;
        final String[] retQn = resolveReturningValueType(returningValueType, returningValueTypeNs);
        final boolean[] retApplied = { false };
        final List<String> retWarn = new ArrayList<>();
        IProject project = ProjectResolver.resolve(projectName);
        if (project == null)
        {
            return ProjectResolver.notFound(projectName).toJson();
        }
        final IV8Project v8Project = BmObjectHelper.v8ProjectOf(project);
        final String[] defaultsLost = { null };
        final EditMetadataTool.SynonymResult[] synOut = { null };
        BmObjectHelper.Result r = BmObjectHelper.executeWriteOnObject(project, ownerFqn, dryRun,
            (tx, owner) -> {
                String ecName = owner.eClass().getName();
                if (!"WebService".equals(ecName)) //$NON-NLS-1$
                {
                    throw new RuntimeException("Unsupported owner type '" + ecName //$NON-NLS-1$
                        + "' is not a WebService."); //$NON-NLS-1$
                }
                @SuppressWarnings("unchecked")
                EList<MdObject> ops = (EList<MdObject>) owner.getClass()
                    .getMethod("getOperations").invoke(owner); //$NON-NLS-1$
                if (BmObjectHelper.findByName(ops, name) != null)
                {
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("name", name); //$NON-NLS-1$
                    data.put("ownerFqn", ownerFqn); //$NON-NLS-1$
                    throw new MetadataGuards.BlockedGuardException(MetadataGuards.Verdict.block(
                        "WebService Operation already exists: " + name, //$NON-NLS-1$
                        "Pick a different name or remove the existing operation first.", //$NON-NLS-1$
                        new MetadataGuards.ErrorTag(ErrorTags.ALREADY_EXISTS.wire(), data)));
                }
                MdObject op = BmObjectHelper.createChildObject("WebServiceOperation", v8Project, //$NON-NLS-1$
                    lost -> defaultsLost[0] = lost);
                if (op == null)
                {
                    op = BmObjectHelper.createChildObject("Operation", v8Project, //$NON-NLS-1$
                        lost -> defaultsLost[0] = lost);
                }
                if (op == null)
                {
                    throw new RuntimeException("Cannot create WebServiceOperation - factory unavailable."); //$NON-NLS-1$
                }
                op.setName(name);
                synOut[0] = EditMetadataTool.applyMdObjectSynonym(op, synonym, name, project);
                EditMetadataTool.applyOptionalString(op, "setProcedureName", resolvedHandler); //$NON-NLS-1$
                if (fTransactional != null)
                {
                    applyOptionalBoolean(op, "setTransactional", fTransactional); //$NON-NLS-1$
                }
                applyReturningValueType(op, retQn, retApplied, retWarn);
                ops.add(op);
                return name + " -> " + resolvedHandler; //$NON-NLS-1$
            });
        if (r.ok)
        {
            r.tags.put("handler", resolvedHandler); //$NON-NLS-1$
            Map<String, Object> rv = new LinkedHashMap<>();
            rv.put("applied", retApplied[0]); //$NON-NLS-1$
            rv.put("nsUri", retQn[0]); //$NON-NLS-1$
            rv.put("localName", retQn[1]); //$NON-NLS-1$
            r.tags.put("returningValueType", rv); //$NON-NLS-1$
            if (!retWarn.isEmpty())
            {
                r.tags.put("returningValueTypeWarnings", retWarn); //$NON-NLS-1$
            }
            if (withHandlerStub && !dryRun)
            {
                String serviceName = ownerFqn.startsWith("WebService.") //$NON-NLS-1$
                    ? ownerFqn.substring("WebService.".length()) : null; //$NON-NLS-1$
                if (serviceName != null && !serviceName.isEmpty())
                {
                    try
                    {
                        String stubPath = appendWebServiceHandlerStubIfMissing(
                            project, serviceName, resolvedHandler);
                        Map<String, Object> stubInfo = new LinkedHashMap<>();
                        stubInfo.put("module", stubPath); //$NON-NLS-1$
                        stubInfo.put("handler", resolvedHandler); //$NON-NLS-1$
                        r.tags.put("handlerStub", stubInfo); //$NON-NLS-1$
                    }
                    catch (Exception stubEx)
                    {
                        Map<String, Object> stubErr = new LinkedHashMap<>();
                        stubErr.put("error", stubEx.getMessage()); //$NON-NLS-1$
                        r.tags.put("handlerStubFailed", stubErr); //$NON-NLS-1$
                    }
                }
            }
            else
            {
                r.tags.put("hint", //$NON-NLS-1$
                    "Insert the handler procedure manually via write_module_source, or " //$NON-NLS-1$
                        + "re-run with withHandlerStub=true. Signature: " //$NON-NLS-1$
                        + "Функция " + resolvedHandler + "() Экспорт ... КонецФункции"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        if (defaultsLost[0] != null)
        {
            r.tags.put("defaultsWarning", defaultsLost[0]); //$NON-NLS-1$
        }
        EditMetadataTool.addSynonymTags(r, synOut[0]);
        return EditMetadataTool.formatResult(r, "add_web_service_operation"); //$NON-NLS-1$
    }

    String opRemoveWebServiceOperation(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String ownerFqn = JsonUtils.extractStringArgument(params, "ownerFqn"); //$NON-NLS-1$
        String name = JsonUtils.extractStringArgument(params, "name"); //$NON-NLS-1$
        boolean dryRun = JsonUtils.extractBooleanArgument(params, "dryRun", false); //$NON-NLS-1$

        String err = EditMetadataTool.requireNonEmpty(projectName, "projectName") //$NON-NLS-1$
            + EditMetadataTool.requireNonEmpty(ownerFqn, "ownerFqn") //$NON-NLS-1$
            + EditMetadataTool.requireNonEmpty(name, "name"); //$NON-NLS-1$
        if (!err.isEmpty())
        {
            return ToolResult.error(err.trim()).toJson();
        }
        IProject project = ProjectResolver.resolve(projectName);
        if (project == null)
        {
            return ProjectResolver.notFound(projectName).toJson();
        }
        BmObjectHelper.Result r = BmObjectHelper.executeWriteOnObject(project, ownerFqn, dryRun,
            (tx, owner) -> {
                String ecName = owner.eClass().getName();
                if (!"WebService".equals(ecName)) //$NON-NLS-1$
                {
                    throw new RuntimeException("Unsupported owner type '" + ecName //$NON-NLS-1$
                        + "' is not a WebService."); //$NON-NLS-1$
                }
                @SuppressWarnings("unchecked")
                EList<MdObject> ops = (EList<MdObject>) owner.getClass()
                    .getMethod("getOperations").invoke(owner); //$NON-NLS-1$
                MdObject target = BmObjectHelper.findByName(ops, name);
                if (target == null)
                {
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("name", name); //$NON-NLS-1$
                    data.put("ownerFqn", ownerFqn); //$NON-NLS-1$
                    throw new MetadataGuards.BlockedGuardException(MetadataGuards.Verdict.block(
                        "WebService Operation not found: " + name, //$NON-NLS-1$
                        "Check the operation name.", //$NON-NLS-1$
                        new MetadataGuards.ErrorTag(ErrorTags.NOT_FOUND.wire(), data)));
                }
                ops.remove(target);
                return name;
            });
        return EditMetadataTool.formatResult(r, "remove_web_service_operation"); //$NON-NLS-1$
    }

    String opAddOperationParameter(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String ownerFqn = JsonUtils.extractStringArgument(params, "ownerFqn"); //$NON-NLS-1$
        String operationName = JsonUtils.extractStringArgument(params, "operationName"); //$NON-NLS-1$
        String name = JsonUtils.extractStringArgument(params, "name"); //$NON-NLS-1$
        final String synonym = JsonUtils.extractStringArgument(params, "synonym"); //$NON-NLS-1$
        String valueType = JsonUtils.extractStringArgument(params, "valueType"); //$NON-NLS-1$
        String valueTypeNs = JsonUtils.extractStringArgument(params, "valueTypeNs"); //$NON-NLS-1$
        String direction = JsonUtils.extractStringArgument(params, "transferDirection"); //$NON-NLS-1$
        boolean nillable = JsonUtils.extractBooleanArgument(params, "nillable", false); //$NON-NLS-1$
        boolean dryRun = JsonUtils.extractBooleanArgument(params, "dryRun", false); //$NON-NLS-1$

        String err = EditMetadataTool.requireNonEmpty(projectName, "projectName") //$NON-NLS-1$
            + EditMetadataTool.requireNonEmpty(ownerFqn, "ownerFqn") //$NON-NLS-1$
            + EditMetadataTool.requireNonEmpty(operationName, "operationName") //$NON-NLS-1$
            + EditMetadataTool.requireNonEmpty(name, "name"); //$NON-NLS-1$
        if (!err.isEmpty())
        {
            return ToolResult.error(err.trim()).toJson();
        }
        IProject project = ProjectResolver.resolve(projectName);
        if (project == null)
        {
            return ProjectResolver.notFound(projectName).toJson();
        }

        final String[] qn = parseQNameArg(valueType, valueTypeNs);
        final String fDirection = direction;
        final boolean fNillable = nillable;
        final boolean[] typeApplied = { false };
        final List<String> warn = new ArrayList<>();

        final IV8Project v8Project = BmObjectHelper.v8ProjectOf(project);
        final String[] defaultsLost = { null };
        final EditMetadataTool.SynonymResult[] synOut = { null };
        BmObjectHelper.Result r = BmObjectHelper.executeWriteOnObject(project, ownerFqn, dryRun,
            (tx, owner) -> {
                String ecName = owner.eClass().getName();
                if (!"WebService".equals(ecName)) //$NON-NLS-1$
                {
                    throw new RuntimeException("Unsupported owner type '" + ecName //$NON-NLS-1$
                        + "' is not a WebService. HTTP services are untyped and have no operation " //$NON-NLS-1$
                        + "parameters."); //$NON-NLS-1$
                }
                @SuppressWarnings("unchecked")
                EList<MdObject> ops = (EList<MdObject>) owner.getClass()
                    .getMethod("getOperations").invoke(owner); //$NON-NLS-1$
                MdObject operation = BmObjectHelper.findByName(ops, operationName);
                if (operation == null)
                {
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("operationName", operationName); //$NON-NLS-1$
                    data.put("ownerFqn", ownerFqn); //$NON-NLS-1$
                    throw new MetadataGuards.BlockedGuardException(MetadataGuards.Verdict.block(
                        "WebService Operation not found: " + operationName, //$NON-NLS-1$
                        "Create it first via add_web_service_operation.", //$NON-NLS-1$
                        new MetadataGuards.ErrorTag(ErrorTags.NOT_FOUND.wire(), data)));
                }
                @SuppressWarnings("unchecked")
                EList<MdObject> plist = (EList<MdObject>) operation.getClass()
                    .getMethod("getParameters").invoke(operation); //$NON-NLS-1$
                if (BmObjectHelper.findByName(plist, name) != null)
                {
                    Map<String, Object> data = new LinkedHashMap<>();
                    data.put("name", name); //$NON-NLS-1$
                    data.put("operationName", operationName); //$NON-NLS-1$
                    throw new MetadataGuards.BlockedGuardException(MetadataGuards.Verdict.block(
                        "Operation parameter already exists: " + name, //$NON-NLS-1$
                        "Pick a different name or remove it first.", //$NON-NLS-1$
                        new MetadataGuards.ErrorTag(ErrorTags.ALREADY_EXISTS.wire(), data)));
                }
                MdObject param = BmObjectHelper.createChildObject("Parameter", v8Project, //$NON-NLS-1$
                    lost -> defaultsLost[0] = lost);
                if (param == null)
                {
                    throw new RuntimeException("Cannot create Parameter - " //$NON-NLS-1$
                        + "MdClassFactory.createParameter() unavailable on this EDT runtime."); //$NON-NLS-1$
                }
                param.setName(name);
                synOut[0] = EditMetadataTool.applyMdObjectSynonym(param, synonym, name, project);
                if (qn != null)
                {
                    Object qname = BmDefinedTypeHelper.createQName(qn[0], qn[1]);
                    if (qname != null)
                    {
                        java.lang.reflect.Method setter =
                            EditMetadataTool.findSingleArgSetter(param.getClass(), "setXdtoValueType"); //$NON-NLS-1$
                        if (setter != null)
                        {
                            setter.invoke(param, qname);
                            typeApplied[0] = true;
                        }
                        else
                        {
                            warn.add("setXdtoValueType not found on Parameter"); //$NON-NLS-1$
                        }
                    }
                    else
                    {
                        warn.add("QName factory unreachable - value type not set"); //$NON-NLS-1$
                    }
                }
                if (fDirection != null && !fDirection.trim().isEmpty())
                {
                    Object dir = resolveTransferDirection(fDirection);
                    if (dir != null)
                    {
                        java.lang.reflect.Method setter =
                            EditMetadataTool.findSingleArgSetter(param.getClass(), "setTransferDirection"); //$NON-NLS-1$
                        if (setter != null)
                        {
                            setter.invoke(param, dir);
                        }
                    }
                    else
                    {
                        warn.add("unknown transferDirection '" + fDirection //$NON-NLS-1$
                            + "' (use IN / OUT / IN_OUT)"); //$NON-NLS-1$
                    }
                }
                if (fNillable)
                {
                    applyOptionalBoolean(param, "setNillable", true); //$NON-NLS-1$
                }
                plist.add(param);
                return operationName + "." + name; //$NON-NLS-1$
            });
        if (r.ok)
        {
            Map<String, Object> ti = new LinkedHashMap<>();
            ti.put("valueTypeApplied", typeApplied[0]); //$NON-NLS-1$
            if (qn != null)
            {
                ti.put("nsUri", qn[0]); //$NON-NLS-1$
                ti.put("localName", qn[1]); //$NON-NLS-1$
            }
            r.tags.put("valueType", ti); //$NON-NLS-1$
            if (!warn.isEmpty())
            {
                r.tags.put("warnings", warn); //$NON-NLS-1$
            }
        }
        if (defaultsLost[0] != null)
        {
            r.tags.put("defaultsWarning", defaultsLost[0]); //$NON-NLS-1$
        }
        EditMetadataTool.addSynonymTags(r, synOut[0]);
        return EditMetadataTool.formatResult(r, "add_operation_parameter"); //$NON-NLS-1$
    }

    String opCreateHttpService(Map<String, String> params)
    {
        String projectName = JsonUtils.extractStringArgument(params, "projectName"); //$NON-NLS-1$
        String name = JsonUtils.extractStringArgument(params, "name"); //$NON-NLS-1$
        String synonym = JsonUtils.extractStringArgument(params, "synonym"); //$NON-NLS-1$
        boolean dryRun = JsonUtils.extractBooleanArgument(params, "dryRun", false); //$NON-NLS-1$

        String err = EditMetadataTool.requireNonEmpty(projectName, "projectName") //$NON-NLS-1$
            + EditMetadataTool.requireNonEmpty(name, "name"); //$NON-NLS-1$
        if (!err.isEmpty())
        {
            return ToolResult.error(err.trim()).toJson();
        }
        IProject project = ProjectResolver.resolve(projectName);
        if (project == null)
        {
            return ProjectResolver.notFound(projectName).toJson();
        }
        IConfigurationProvider configProvider = Activator.getDefault().getConfigurationProvider();
        Configuration config = configProvider != null ? configProvider.getConfiguration(project) : null;
        if (config == null)
        {
            return ToolResult.error("Configuration not available for project: " + projectName) //$NON-NLS-1$
                .toJson();
        }

        // Optional inputs with platform-valid defaults. The 1C platform
        // rejects rootURL with slashes ("Invalid rootURL") - it must be a
        // single identifier ([a-zA-Z0-9_]+). Empty/"/" url templates are also
        // rejected as "Неверный формат шаблона".
        String rootURL = JsonUtils.extractStringArgument(params, "rootURL"); //$NON-NLS-1$
        // Named by the request or defaulted from the name: only the first takes part in the
        // comparison below, because a default is not something the caller asked for.
        boolean rootURLNamed = rootURL != null && !rootURL.isEmpty();
        if (rootURL == null || rootURL.isEmpty())
        {
            rootURL = name;
        }
        else
        {
            while (rootURL.startsWith("/")) //$NON-NLS-1$
            {
                rootURL = rootURL.substring(1);
            }
            while (rootURL.endsWith("/")) //$NON-NLS-1$
            {
                rootURL = rootURL.substring(0, rootURL.length() - 1);
            }
            if (rootURL.isEmpty())
            {
                rootURL = name;
            }
            if (rootURL.indexOf('/') >= 0)
            {
                return ToolResult.error("rootURL '" + rootURL //$NON-NLS-1$
                    + "' contains '/' which is invalid in EDT 2026.1. " //$NON-NLS-1$
                    + "The root URL must be a single identifier (letters, digits, underscore). " //$NON-NLS-1$
                    + "Use e.g. 'apiOrders' or 'api_orders' instead.") //$NON-NLS-1$
                    .toJson();
            }
        }
        String aliases = JsonUtils.extractStringArgument(params, "aliases"); //$NON-NLS-1$
        Boolean reuseSessions = JsonUtils.extractBooleanArgumentNullable(params, "reuseSessions"); //$NON-NLS-1$
        Integer sessionMaxAge = JsonUtils.extractIntegerArgument(params, "sessionMaxAge"); //$NON-NLS-1$

        String urlTemplateName = JsonUtils.extractStringArgument(params, "urlTemplateName"); //$NON-NLS-1$
        if (urlTemplateName == null || urlTemplateName.isEmpty())
        {
            urlTemplateName = "Template1"; //$NON-NLS-1$
        }
        String urlTemplate = JsonUtils.extractStringArgument(params, "urlTemplate"); //$NON-NLS-1$
        if (urlTemplate == null || urlTemplate.isEmpty() || "/".equals(urlTemplate)) //$NON-NLS-1$
        {
            urlTemplate = "/" + urlTemplateName; //$NON-NLS-1$
        }
        String templateRefusal = urlTemplateRefusal(urlTemplate);
        if (templateRefusal != null)
        {
            return ToolResult.error(templateRefusal).put("urlTemplate", urlTemplate).toJson(); //$NON-NLS-1$
        }
        String methodName = JsonUtils.extractStringArgument(params, "methodName"); //$NON-NLS-1$
        if (methodName == null || methodName.isEmpty())
        {
            methodName = "Get"; //$NON-NLS-1$
        }
        String httpMethod = JsonUtils.extractStringArgument(params, "httpMethod"); //$NON-NLS-1$
        if (httpMethod == null || httpMethod.isEmpty())
        {
            httpMethod = "GET"; //$NON-NLS-1$
        }
        if (!VALID_HTTP_METHODS.contains(httpMethod))
        {
            return ToolResult.error("Invalid httpMethod '" + httpMethod //$NON-NLS-1$
                + "'. Allowed (case-sensitive): " //$NON-NLS-1$
                + String.join(", ", VALID_HTTP_METHODS)).toJson(); //$NON-NLS-1$
        }
        String handlerParam = JsonUtils.extractStringArgument(params, "handler"); //$NON-NLS-1$
        final String handler = (handlerParam != null && !handlerParam.isEmpty())
            ? handlerParam : (urlTemplateName + methodName);
        boolean createModule = JsonUtils.extractBooleanArgument(params, "createModule", true); //$NON-NLS-1$
        boolean withHandlerStub = JsonUtils.extractBooleanArgument(params, "withHandlerStub", true); //$NON-NLS-1$

        MdObject alreadyThere = MetadataTypeCatalog.findObject(config, "HTTPService", name); //$NON-NLS-1$
        if (alreadyThere != null && !dryRun)
        {
            Map<String, Object> asked = new LinkedHashMap<>();
            if (rootURLNamed)
            {
                asked.put("getRootURL", rootURL); //$NON-NLS-1$
            }
            if (aliases != null && !aliases.isEmpty())
            {
                asked.put("getAliases", aliases); //$NON-NLS-1$
            }
            if (reuseSessions != null)
            {
                asked.put("getReuseSessions", reuseSessions ? "USE" : "DONT_USE"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
            if (sessionMaxAge != null)
            {
                asked.put("getSessionMaxAge", sessionMaxAge); //$NON-NLS-1$
            }
            Map<String, String> children = new LinkedHashMap<>();
            String namedTemplate = JsonUtils.extractStringArgument(params, "urlTemplateName"); //$NON-NLS-1$
            if (namedTemplate != null && !namedTemplate.isEmpty())
            {
                children.put("getUrlTemplates", namedTemplate); //$NON-NLS-1$
            }
            String body = createModule ? (withHandlerStub ? buildHttpServiceModuleStub(handler) : "") : null; //$NON-NLS-1$
            return completeExistingService(project, "HTTPService", name, alreadyThere, asked, //$NON-NLS-1$
                children, "HTTPServices", body); //$NON-NLS-1$
        }

        IBmModelManager bmModelManager = Activator.getDefault().getBmModelManager();
        IBmModel bmModel = bmModelManager != null ? bmModelManager.getModel(project) : null;
        if (bmModel == null)
        {
            return ToolResult.error("BM model not available").toJson(); //$NON-NLS-1$
        }

        final String fRootURL = rootURL;
        final String fAliases = aliases;
        final Boolean fReuseSessions = reuseSessions;
        final Integer fSessionMaxAge = sessionMaxAge;
        final String fUrlTemplateName = urlTemplateName;
        final String fUrlTemplate = urlTemplate;
        final String fMethodName = methodName;
        final String fHttpMethod = httpMethod;
        final String fHandler = handler;

        final IV8Project v8Project = BmObjectHelper.v8ProjectOf(project);
        final String[] defaultsLost = { null };
        final EditMetadataTool.SynonymResult[] serviceSynOut = { null };
        final EditMetadataTool.SynonymResult[] urlTemplateSynOut = { null };
        final EditMetadataTool.SynonymResult[] methodSynOut = { null };
        StringBuilder finalErr = new StringBuilder();
        try
        {
            bmModel.getGlobalContext().execute(
                (IBmTask) new AbstractBmTask<Void>("edit_metadata.createHttpService") //$NON-NLS-1$
            {
                @Override
                public Void execute(IBmTransaction tx, IProgressMonitor pm)
                {
                    MdObject service = BmObjectHelper.createChildObject("HTTPService", v8Project, //$NON-NLS-1$
                        lost -> defaultsLost[0] = lost);
                    if (service == null)
                    {
                        finalErr.append("Cannot create HTTPService - " //$NON-NLS-1$
                            + "MdClassFactory.createHTTPService() and MdClassPackage " //$NON-NLS-1$
                            + "lookup both unavailable on this EDT runtime."); //$NON-NLS-1$
                        return null;
                    }
                    service.setName(name);
                    serviceSynOut[0] = EditMetadataTool.applyMdObjectSynonym(service, synonym, name,
                        project);
                    EditMetadataTool.applyOptionalString(service, "setRootURL", fRootURL); //$NON-NLS-1$
                    EditMetadataTool.applyOptionalString(service, "setAliases", fAliases); //$NON-NLS-1$
                    // HTTPService.setReuseSessions takes the SessionReuseMode enum (Use/DontUse/AutoUse),
                    // not a boolean - applyOptionalBoolean would find no boolean setter and no-op, leaving
                    // reuse silently unset. Map the boolean wire flag (true = reuse -> Use, false -> DontUse)
                    // onto the enum setter. AutoUse is not reachable through this boolean; leave it to the
                    // platform default when the argument is omitted.
                    if (fReuseSessions != null)
                    {
                        applyEnumByName(service, "setReuseSessions", //$NON-NLS-1$
                            fReuseSessions ? "USE" : "DONT_USE"); //$NON-NLS-1$ //$NON-NLS-2$
                    }
                    if (fSessionMaxAge != null)
                    {
                        // The integer setter reports nothing when the class does not have it, and
                        // measured on the stand 12.09 the value then lands nowhere: the answer says
                        // success, the .mdo has no sessionMaxAge. A promised number that did not
                        // land fails the call.
                        String ageProblem = requireOptionalInteger(service, "setSessionMaxAge", //$NON-NLS-1$
                            fSessionMaxAge);
                        if (ageProblem != null)
                        {
                            throw new RuntimeException(ageProblem);
                        }
                    }
                    if (!BmObjectHelper.addToConfiguration(config, service))
                    {
                        finalErr.append("Created HTTPService but failed to attach it to the " //$NON-NLS-1$
                            + "configuration. Configuration may not expose the httpServices " //$NON-NLS-1$
                            + "collection on this EDT runtime."); //$NON-NLS-1$
                        return null;
                    }
                    // URL template
                    try
                    {
                        @SuppressWarnings("unchecked")
                        EList<MdObject> templates = (EList<MdObject>) service.getClass()
                            .getMethod("getUrlTemplates").invoke(service); //$NON-NLS-1$
                        MdObject tmpl = BmObjectHelper.createChildObject("URLTemplate", v8Project, //$NON-NLS-1$
                            lost -> defaultsLost[0] = lost);
                        if (tmpl == null)
                        {
                            finalErr.append("Cannot create URLTemplate - factory unavailable."); //$NON-NLS-1$
                            return null;
                        }
                        tmpl.setName(fUrlTemplateName);
                        urlTemplateSynOut[0] = EditMetadataTool.applyMdObjectSynonym(tmpl, null,
                            fUrlTemplateName, project);
                        EditMetadataTool.applyOptionalString(tmpl, "setTemplate", fUrlTemplate); //$NON-NLS-1$
                        templates.add(tmpl);
                        // Method
                        @SuppressWarnings("unchecked")
                        EList<MdObject> methods = (EList<MdObject>) tmpl.getClass()
                            .getMethod("getMethods").invoke(tmpl); //$NON-NLS-1$
                        MdObject m = BmObjectHelper.createChildObject("Method", v8Project, //$NON-NLS-1$
                            lost -> defaultsLost[0] = lost);
                        if (m == null)
                        {
                            finalErr.append("Cannot create HTTPService Method - factory unavailable."); //$NON-NLS-1$
                            return null;
                        }
                        m.setName(fMethodName);
                        methodSynOut[0] = EditMetadataTool.applyMdObjectSynonym(m, null,
                            fMethodName, project);
                        EditMetadataTool.applyOptionalString(m, "setHandler", fHandler); //$NON-NLS-1$
                        applyHttpMethodValue(m, fHttpMethod);
                        methods.add(m);
                    }
                    catch (Exception nestedEx)
                    {
                        finalErr.append("Failed to attach URLTemplate / Method: " //$NON-NLS-1$
                            + nestedEx.getMessage());
                        return null;
                    }
                    String fqn = "HTTPService." + name; //$NON-NLS-1$
                    tx.attachTopObject((IBmObject) service, fqn);
                    if (dryRun)
                    {
                        throw new RuntimeException("__DRY_RUN__"); //$NON-NLS-1$
                    }
                    return null;
                }
            });
        }
        catch (Exception e)
        {
            String causeMsg = e.getCause() != null ? e.getCause().getMessage() : e.getMessage();
            if (!"__DRY_RUN__".equals(causeMsg)) //$NON-NLS-1$
            {
                return ToolResult.error("create_http_service failed: " + causeMsg).toJson(); //$NON-NLS-1$
            }
        }
        if (finalErr.length() > 0)
        {
            return ToolResult.error(finalErr.toString()).toJson();
        }

        Map<String, Object> moduleInfo = new LinkedHashMap<>();
        if (!dryRun && createModule)
        {
            try
            {
                String moduleBody = withHandlerStub
                    ? buildHttpServiceModuleStub(handler)
                    : ""; //$NON-NLS-1$
                String modulePath = writeServiceModule(project, "HTTPServices", name, moduleBody); //$NON-NLS-1$
                if (modulePath == null)
                {
                    moduleInfo.put("leftAlone", //$NON-NLS-1$
                        "a module with code in it was already there and was not rewritten"); //$NON-NLS-1$
                }
                else
                {
                    moduleInfo.put("path", modulePath); //$NON-NLS-1$
                    moduleInfo.put("handlerStub", withHandlerStub); //$NON-NLS-1$
                }
            }
            catch (CoreException moduleEx)
            {
                return ToolResult
                    .error("create_http_service put HTTPService." + name //$NON-NLS-1$
                        + " into the configuration and could not write its module: " //$NON-NLS-1$
                        + moduleEx.getMessage() + ". Call create_http_service again with the same " //$NON-NLS-1$
                        + "arguments to finish it, or write the module with write_module_source.") //$NON-NLS-1$
                    .put("fqn", "HTTPService." + name) //$NON-NLS-1$ //$NON-NLS-2$
                    .put("cause", "module_write_failed") //$NON-NLS-1$ //$NON-NLS-2$
                    .toJson();
            }
        }

        ToolResult result = ToolResult.success()
            .put("operation", "create_http_service") //$NON-NLS-1$ //$NON-NLS-2$
            .put("name", name) //$NON-NLS-1$
            .put("fqn", "HTTPService." + name) //$NON-NLS-1$ //$NON-NLS-2$
            .put("rootURL", rootURL) //$NON-NLS-1$
            .put("urlTemplate", //$NON-NLS-1$
                urlTemplateName + " " + urlTemplate) //$NON-NLS-1$
            .put("method", //$NON-NLS-1$
                methodName + " " + httpMethod + " -> " + handler) //$NON-NLS-1$ //$NON-NLS-2$
            .put("dryRun", dryRun); //$NON-NLS-1$
        EditMetadataTool.putSynonymTags(result, serviceSynOut[0]);
        if (urlTemplateSynOut[0] != null && urlTemplateSynOut[0].applied)
        {
            result.put("urlTemplateSynonym", urlTemplateSynOut[0].value); //$NON-NLS-1$
            if (urlTemplateSynOut[0].source != null)
            {
                result.put("urlTemplateSynonymSource", urlTemplateSynOut[0].source); //$NON-NLS-1$
            }
        }
        if (methodSynOut[0] != null && methodSynOut[0].applied)
        {
            result.put("methodSynonym", methodSynOut[0].value); //$NON-NLS-1$
            if (methodSynOut[0].source != null)
            {
                result.put("methodSynonymSource", methodSynOut[0].source); //$NON-NLS-1$
            }
        }
        if (defaultsLost[0] != null)
        {
            result.put("defaultsWarning", defaultsLost[0]); //$NON-NLS-1$
        }
        if (!moduleInfo.isEmpty())
        {
            result.put("module", moduleInfo); //$NON-NLS-1$
        }
        result.put("hint", //$NON-NLS-1$
            "Handler stub returns 200 OK. Edit it via write_module_source " //$NON-NLS-1$
                + "with objectName=HTTPService." + name + " moduleType=Module."); //$NON-NLS-1$ //$NON-NLS-2$
        return result.toJson();
    }

    // ---- Cluster-local helpers --------------------------------------------

    private static String[] parseQNameArg(String typeStr, String nsArg)
    {
        if (typeStr == null || typeStr.trim().isEmpty())
        {
            return null;
        }
        String s = typeStr.trim();
        if (s.startsWith("{")) //$NON-NLS-1$
        {
            int close = s.indexOf('}');
            if (close > 0)
            {
                return new String[] { s.substring(1, close), s.substring(close + 1) };
            }
        }
        String ns = (nsArg != null && !nsArg.trim().isEmpty()) ? nsArg.trim() : XSD_NS;
        return new String[] { ns, s };
    }

    /**
     * The return value type of a web-service operation, as a namespace and a local name. An
     * argument naming no type answers the XSD string type: the platform refuses to load a
     * configuration whose WebService operation carries an empty return value type, reporting the
     * XDTO error {@code Тип: {http://www.w3.org/2001/XMLSchema}QName}.
     *
     * @param typeStr the returningValueType argument, or {@code null} when none was given
     * @param nsArg the returningValueTypeNs argument, or {@code null} when none was given
     * @return the namespace and the local name, never {@code null}
     */
    static String[] resolveReturningValueType(String typeStr, String nsArg)
    {
        String[] parsed = parseQNameArg(typeStr, nsArg);
        return parsed != null ? parsed
            : new String[] { XSD_NS, DEFAULT_RETURNING_VALUE_TYPE };
    }

    /**
     * Writes the return value type of a web-service operation.
     *
     * @param op the operation
     * @param type the namespace and local name the return value type names
     * @param applied set to true when the type was written
     * @param warnings collects the reason the type was left unwritten, when it was
     * @throws Exception when the reflective setter call fails
     */
    static void applyReturningValueType(MdObject op, String[] type, boolean[] applied,
        List<String> warnings) throws Exception
    {
        Object qname = BmDefinedTypeHelper.createQName(type[0], type[1]);
        if (qname == null)
        {
            warnings.add("QName factory unreachable - return value type not set"); //$NON-NLS-1$
            return;
        }
        java.lang.reflect.Method setter =
            EditMetadataTool.findSingleArgSetter(op.getClass(), "setXdtoReturningValueType"); //$NON-NLS-1$
        if (setter == null)
        {
            warnings.add("setXdtoReturningValueType not found on Operation"); //$NON-NLS-1$
            return;
        }
        setter.invoke(op, qname);
        applied[0] = true;
    }

    private static Object resolveTransferDirection(String value)
    {
        String literal = value.trim().toUpperCase(Locale.ROOT);
        if (literal.equals("INOUT")) //$NON-NLS-1$
        {
            literal = "IN_OUT"; //$NON-NLS-1$
        }
        if (!literal.equals("IN") && !literal.equals("OUT") && !literal.equals("IN_OUT")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            return null;
        }
        try
        {
            Class<?> td = Class.forName("com._1c.g5.v8.dt.metadata.mdclass.TransferDirection"); //$NON-NLS-1$
            return td.getField(literal).get(null);
        }
        catch (Exception e)
        {
            Activator.logWarning("resolveTransferDirection failed: " + e.getMessage()); //$NON-NLS-1$
            return null;
        }
    }

    private static String appendHandlerStubIfMissing(IProject project, String serviceName,
        String handler) throws Exception
    {
        return appendServiceHandlerStubIfMissing(project, "HTTPServices", serviceName, handler, //$NON-NLS-1$
            buildHttpServiceModuleStub(handler));
    }

    /**
     * Appends the stub of a service handler to the service module, unless the module already
     * declares that handler.
     * <p>
     * The handler is looked for among the methods the module declares rather than in its text, so a
     * name that only opens a longer one, a mention in a comment and a mention in a string literal
     * are not taken for a declaration. A module that cannot be read as module text refuses the
     * stub with its file untouched, because over such a module the handlers it already declares
     * cannot be told apart.
     * </p>
     *
     * @param project the project that holds the service
     * @param kindFolder the folder service modules of this kind live in
     * @param serviceName the service name
     * @param handler the handler name the request named
     * @param stub the stub to write when the module does not declare the handler
     * @return the workspace path of the module
     * @throws Exception when the directory cannot be created or the module cannot be written
     */
    private static String appendServiceHandlerStubIfMissing(IProject project, String kindFolder,
        String serviceName, String handler, String stub) throws Exception
    {
        org.eclipse.core.resources.IFolder srcFolder = project.getFolder("src"); //$NON-NLS-1$
        org.eclipse.core.resources.IContainer base = srcFolder.exists()
            ? srcFolder : (org.eclipse.core.resources.IContainer) project;
        org.eclipse.core.resources.IFolder services = base.getFolder(
            new org.eclipse.core.runtime.Path(kindFolder));
        if (!services.exists())
        {
            services.create(true, true, null);
        }
        org.eclipse.core.resources.IFolder serviceDir = services.getFolder(serviceName);
        if (!serviceDir.exists())
        {
            serviceDir.create(true, true, null);
        }
        org.eclipse.core.resources.IFile moduleFile = serviceDir.getFile("Module.bsl"); //$NON-NLS-1$
        String existing;
        if (moduleFile.exists())
        {
            try (java.io.InputStream is = moduleFile.getContents())
            {
                existing = new String(is.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            }
        }
        else
        {
            existing = ""; //$NON-NLS-1$
        }
        if (declaresHandlerFunction(existing, handler, moduleFile.getFullPath().toString()))
        {
            return moduleFile.getFullPath().toString();
        }
        String newContent;
        if (existing.isEmpty())
        {
            newContent = stub;
        }
        else
        {
            String sep = existing.endsWith("\n") ? "\n" : "\n\n"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            String stubAppend = stub.startsWith("﻿") ? stub.substring(1) : stub; //$NON-NLS-1$
            newContent = existing + sep + stubAppend;
        }
        // The stub is built with \n and the module it is appended to may be CRLF, so the join above
        // can leave a mixture. Settle the whole text on one delimiter before it reaches disk.
        newContent = ru.aiedt.mcp.server.support.LineDelimiters.rewrite(newContent,
            ru.aiedt.mcp.server.support.LineDelimiters.of(moduleFile));
        byte[] bytes = newContent.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        java.io.ByteArrayInputStream stream = new java.io.ByteArrayInputStream(bytes);
        if (moduleFile.exists())
        {
            moduleFile.setContents(stream, true, true, null);
        }
        else
        {
            moduleFile.create(stream, true, null);
        }
        return moduleFile.getFullPath().toString();
    }

    /**
     * Whether the service module already declares the handler, answered by the methods the module
     * declares rather than by a search in its text.
     *
     * @param moduleText the module as it stands, or an empty string when it has no file
     * @param handler the handler name the request named
     * @param modulePath the module's workspace path, for the refusal text
     * @return true when a function of that name is declared
     */
    private static boolean declaresHandlerFunction(String moduleText, String handler,
        String modulePath)
    {
        try
        {
            return BslMethodDeclarations.declaresFunction(moduleText, handler);
        }
        catch (BslMethodDeclarations.ParseFailure unparsable)
        {
            throw new RuntimeException("the handler stub was not written: " + modulePath //$NON-NLS-1$
                + " " + unparsable.getMessage() //$NON-NLS-1$
                + ", so the handlers it already declares cannot be told apart"); //$NON-NLS-1$
        }
    }

    /**
     * Appends the stub of a web service handler to the service module, unless the module already
     * declares that handler.
     *
     * @param project the project that holds the service
     * @param serviceName the service name
     * @param handler the handler name the request named
     * @return the workspace path of the module
     * @throws Exception when the directory cannot be created or the module cannot be written
     */
    private static String appendWebServiceHandlerStubIfMissing(IProject project, String serviceName,
        String handler) throws Exception
    {
        return appendServiceHandlerStubIfMissing(project, "WebServices", serviceName, handler, //$NON-NLS-1$
            buildWebServiceModuleStub(handler));
    }

    private static String buildWebServiceModuleStub(String handler)
    {
        return "﻿" //$NON-NLS-1$
            + "// Web service handler. Returns empty string by default.\n" //$NON-NLS-1$
            + "// Insert your business logic here.\n" //$NON-NLS-1$
            + "Функция " + handler + "() Экспорт\n" //$NON-NLS-1$ //$NON-NLS-2$
            + "\tВозврат \"\";\n" //$NON-NLS-1$
            + "КонецФункции\n"; //$NON-NLS-1$
    }


    private static final Set<String> VALID_HTTP_METHODS =
        new LinkedHashSet<>(Arrays.asList(
            "GET", "POST", "PUT", "DELETE", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "PATCH", "HEAD", "OPTIONS", "TRACE", "CONNECT", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "MERGE", "PROPFIND", "PROPPATCH", "MKCOL", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "COPY", "MOVE", "LOCK", "UNLOCK", "Any")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$

    private static void applyHttpMethodValue(MdObject method, String httpMethod)
    {
        for (java.lang.reflect.Method m : method.getClass().getMethods())
        {
            if (!"setHttpMethod".equals(m.getName()) || m.getParameterCount() != 1) //$NON-NLS-1$
            {
                continue;
            }
            Class<?> p = m.getParameterTypes()[0];
            try
            {
                if (p == String.class)
                {
                    m.invoke(method, httpMethod);
                    return;
                }
                if (p.isEnum())
                {
                    // EDT enum constants are upper-case; the wire vocabulary carries the mixed-case
                    // verb "Any" (a valid HTTP method that maps to HTTPMethod.ANY). resolveEnumConstant
                    // tries the name as given and then its upper-case form, so "Any" -> ANY resolves
                    // instead of throwing IllegalArgumentException and leaving the field unset.
                    Object enumValue = resolveEnumConstant(p, httpMethod);
                    if (enumValue != null)
                    {
                        m.invoke(method, enumValue);
                        return;
                    }
                }
            }
            catch (Exception ignored)
            {
                // Try next overload.
            }
        }
    }

    private static void applyOptionalBoolean(MdObject target, String setterName, Boolean value)
    {
        if (value == null)
        {
            return;
        }
        for (java.lang.reflect.Method m : target.getClass().getMethods())
        {
            if (!setterName.equals(m.getName()) || m.getParameterCount() != 1)
            {
                continue;
            }
            Class<?> p = m.getParameterTypes()[0];
            if (p == boolean.class || p == Boolean.class)
            {
                try
                {
                    m.invoke(target, value);
                    return;
                }
                catch (Exception e)
                {
                    Activator.logWarning(setterName + " on " + target.eClass().getName() //$NON-NLS-1$
                        + " failed: " + e.getMessage()); //$NON-NLS-1$
                    return;
                }
            }
        }
    }

    /**
     * Reflectively invokes a single-argument enum setter, mapping a wire literal name to the enum
     * constant. EDT enum constants are upper-case; the wire vocabulary may carry mixed-case aliases
     * (the boolean-derived "Use"/"DontUse" for {@code SessionReuseMode}), so the lookup tries the name
     * as given and then its upper-case form. Best-effort, like the other apply* helpers: a missing
     * setter or an unresolved literal is logged and skipped, never thrown.
     *
     * @param target the mdclass object whose enum property to set
     * @param setterName the setter method name (expected to take one enum argument)
     * @param literalName the enum constant name to resolve (case-tolerant)
     */
    private static void applyEnumByName(MdObject target, String setterName, String literalName)
    {
        java.lang.reflect.Method setter = null;
        for (java.lang.reflect.Method m : target.getClass().getMethods())
        {
            if (setterName.equals(m.getName()) && m.getParameterCount() == 1
                && m.getParameterTypes()[0].isEnum())
            {
                setter = m;
                break;
            }
        }
        if (setter == null)
        {
            Activator.logWarning(setterName + " not applied: no single-arg enum setter on " //$NON-NLS-1$
                + target.eClass().getName());
            return;
        }
        Object constant = resolveEnumConstant(setter.getParameterTypes()[0], literalName);
        if (constant == null)
        {
            Activator.logWarning(setterName + " not applied: enum constant '" + literalName //$NON-NLS-1$
                + "' is absent on " + setter.getParameterTypes()[0].getSimpleName()); //$NON-NLS-1$
            return;
        }
        try
        {
            setter.invoke(target, constant);
        }
        catch (Exception e)
        {
            Activator.logWarning(setterName + " on " + target.eClass().getName() //$NON-NLS-1$
                + " failed: " + e.getMessage()); //$NON-NLS-1$
        }
    }

    /**
     * Resolves an enum constant by name, tolerating the case gap between the mixed-case wire
     * vocabulary and the upper-case EDT enum constants. Returns {@code null} when neither the name
     * as given nor its upper-case form matches a constant of {@code enumType}.
     *
     * @param enumType the enum class (a {@link Class} that {@link Class#isEnum()})
     * @param name the literal name to resolve
     * @return the enum constant, or {@code null} if none matches
     */
    @SuppressWarnings({ "unchecked", "rawtypes" })
    private static Object resolveEnumConstant(Class enumType, String name)
    {
        try
        {
            return Enum.valueOf(enumType, name);
        }
        catch (IllegalArgumentException notExact)
        {
            try
            {
                return Enum.valueOf(enumType, name.toUpperCase(Locale.ROOT));
            }
            catch (IllegalArgumentException notUpper)
            {
                return null;
            }
        }
    }

    private static void applyOptionalInteger(MdObject target, String setterName, Integer value)
    {
        if (value == null)
        {
            return;
        }
        for (java.lang.reflect.Method m : target.getClass().getMethods())
        {
            if (!setterName.equals(m.getName()) || m.getParameterCount() != 1)
            {
                continue;
            }
            Class<?> p = m.getParameterTypes()[0];
            if (p == int.class || p == Integer.class)
            {
                try
                {
                    m.invoke(target, value);
                    return;
                }
                catch (Exception e)
                {
                    Activator.logWarning(setterName + " on " + target.eClass().getName() //$NON-NLS-1$
                        + " failed: " + e.getMessage()); //$NON-NLS-1$
                    return;
                }
            }
        }
    }

    /**
     * The integer counterpart of {@link #applyOptionalInteger} that answers when it could not
     * apply.
     *
     * @param target what to write to.
     * @param setterName the setter to call.
     * @param value the value; <code>null</code> applies nothing and is not an error.
     * @return what went wrong, or <code>null</code> when the value landed or none was given
     */
    private static String requireOptionalInteger(MdObject target, String setterName, Integer value)
    {
        if (value == null)
        {
            return null;
        }
        for (java.lang.reflect.Method m : target.getClass().getMethods())
        {
            if (!setterName.equals(m.getName()) || m.getParameterCount() != 1)
            {
                continue;
            }
            Class<?> p = m.getParameterTypes()[0];
            // long too, and the model spells the session's lifetime in it: an int-only scan left
            // the number nowhere to land and read as "the class has no such setter".
            if (p == int.class || p == Integer.class || p == long.class || p == Long.class)
            {
                try
                {
                    m.invoke(target, value);
                    return null;
                }
                catch (Exception e)
                {
                    return setterName + " on " + target.eClass().getName() + " failed: " //$NON-NLS-1$ //$NON-NLS-2$
                        + e.getMessage();
                }
            }
        }
        return "the model class " + target.eClass().getName() + " has no " + setterName //$NON-NLS-1$ //$NON-NLS-2$
            + "(int) - the value cannot land on this EDT runtime. Nothing was written."; //$NON-NLS-1$
    }

    private static String buildHttpServiceModuleStub(String handler)
    {
        return "﻿" //$NON-NLS-1$
            + "// HTTP service handler. Returns 200 OK by default.\n" //$NON-NLS-1$
            + "// Insert your business logic here.\n" //$NON-NLS-1$
            + "Функция " + handler + "(Запрос)\n" //$NON-NLS-1$ //$NON-NLS-2$
            + "\tОтвет = Новый HTTPСервисОтвет(200);\n" //$NON-NLS-1$
            + "\tВозврат Ответ;\n" //$NON-NLS-1$
            + "КонецФункции\n"; //$NON-NLS-1$
    }

    /**
     * Completes a service the configuration already holds, or refuses and names what differs.
     * <p>
     * A repeat call is the ordinary way in here: the first one wrote the description and failed to
     * write the module, so the object exists without one. Only what the request named is compared -
     * an argument the request left out is not weighed against a platform default - and a property
     * this EDT build does not expose is not a difference either. Nothing is overwritten: a module
     * that already carries code is left where it is and the answer says so.
     * </p>
     *
     * @param project the project that holds the service
     * @param typeName the metadata type, for the FQN in the answer
     * @param name the service name
     * @param service the object the configuration already holds
     * @param asked the properties the request named: reader name (alternatives separated by
     *            <code>|</code>) to requested value
     * @param children the child collections the request named: reader name to required child name
     * @param kindFolder the source folder modules of this kind live in
     * @param moduleBody the module to write when it is missing, or <code>null</code> when the request
     *            asked for no module
     * @return a JSON body
     */
    private String completeExistingService(IProject project, String typeName, String name,
        MdObject service, Map<String, Object> asked, Map<String, String> children, String kindFolder,
        String moduleBody)
    {
        String fqn = typeName + "." + name; //$NON-NLS-1$
        String difference = firstDifference(service, asked, children);
        if (difference != null)
        {
            return ToolResult
                .error(fqn + " is already in the configuration and is not what the request " //$NON-NLS-1$
                    + "describes - " + difference + ". Nothing was changed.") //$NON-NLS-1$
                .put("fqn", fqn) //$NON-NLS-1$
                .put("cause", "exists_and_differs") //$NON-NLS-1$ //$NON-NLS-2$
                .put("difference", difference) //$NON-NLS-1$
                .toJson();
        }
        if (moduleBody == null)
        {
            return ToolResult
                .error(fqn + " is already in the configuration and matches the request, and the " //$NON-NLS-1$
                    + "request asked for no module, so there was nothing left to create.") //$NON-NLS-1$
                .put("fqn", fqn) //$NON-NLS-1$
                .put("cause", "exists_complete") //$NON-NLS-1$ //$NON-NLS-2$
                .toJson();
        }
        try
        {
            String path = writeServiceModule(project, kindFolder, name, moduleBody);
            if (path == null)
            {
                return ToolResult
                    .error(fqn + " is already in the configuration, matches the request, and its " //$NON-NLS-1$
                        + "module already carries code, so there was nothing left to create. The " //$NON-NLS-1$
                        + "module was not touched.") //$NON-NLS-1$
                    .put("fqn", fqn) //$NON-NLS-1$
                    .put("cause", "exists_complete") //$NON-NLS-1$ //$NON-NLS-2$
                    .toJson();
            }
            return ToolResult.success()
                .put("fqn", fqn) //$NON-NLS-1$
                .put("completed", "module") //$NON-NLS-1$ //$NON-NLS-2$
                .put("module", path) //$NON-NLS-1$
                .put("message", fqn + " was already in the configuration and matches the request; " //$NON-NLS-1$ //$NON-NLS-2$
                    + "its module was missing and has been written. Nothing else was changed.") //$NON-NLS-1$
                .toJson();
        }
        catch (CoreException moduleFailure)
        {
            return ToolResult
                .error(fqn + " is already in the configuration and its missing module could not be " //$NON-NLS-1$
                    + "written: " + moduleFailure.getMessage()) //$NON-NLS-1$
                .put("fqn", fqn) //$NON-NLS-1$
                .put("cause", "module_write_failed") //$NON-NLS-1$ //$NON-NLS-2$
                .toJson();
        }
    }

    /**
     * The first way an existing service differs from what the request named, or <code>null</code>.
     *
     * @param service the object the configuration holds
     * @param asked reader name (alternatives separated by <code>|</code>) to requested value
     * @param children reader name of a child collection to the child name the request named
     * @return a sentence naming the difference, or <code>null</code> when nothing named differs
     */
    private static String firstDifference(MdObject service, Map<String, Object> asked,
        Map<String, String> children)
    {
        for (Map.Entry<String, Object> entry : asked.entrySet())
        {
            Object current = readProperty(service, entry.getKey());
            if (current == UNREADABLE)
            {
                continue;
            }
            if (!sameValue(current, entry.getValue()))
            {
                return propertyLabel(entry.getKey()) + " is '" + current + "' and the request asks " //$NON-NLS-1$ //$NON-NLS-2$
                    + "for '" + entry.getValue() + "'"; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        for (Map.Entry<String, String> entry : children.entrySet())
        {
            Object collection = readProperty(service, entry.getKey());
            if (collection == UNREADABLE || !(collection instanceof EList))
            {
                continue;
            }
            boolean found = false;
            for (Object child : (EList<?>)collection)
            {
                if (child instanceof MdObject md && entry.getValue().equalsIgnoreCase(md.getName()))
                {
                    found = true;
                    break;
                }
            }
            if (!found)
            {
                return propertyLabel(entry.getKey()) + " has no '" + entry.getValue() + "'"; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return null;
    }

    /** Stands for a property this EDT build does not expose, which is not a difference. */
    private static final Object UNREADABLE = new Object();

    /**
     * Reads a property through the first reader the object actually has.
     *
     * @param object the metadata object
     * @param readers one reader name, or several separated by <code>|</code> - EDT builds disagree
     *            on whether a web service carries its namespace as Namespace or as URL
     * @return the value, or {@link #UNREADABLE} when no reader of that name exists
     */
    private static Object readProperty(MdObject object, String readers)
    {
        for (String reader : readers.split("\\|")) //$NON-NLS-1$
        {
            try
            {
                return object.getClass().getMethod(reader).invoke(object);
            }
            catch (NoSuchMethodException notOnThisBuild)
            {
                continue;
            }
            catch (Exception unreadable)
            {
                Activator.logDebug("Reading " + reader + " failed: " + unreadable); //$NON-NLS-1$ //$NON-NLS-2$
                return UNREADABLE;
            }
        }
        return UNREADABLE;
    }

    /**
     * Whether what the object carries is what the request asked for.
     * <p>
     * An enumerated property reads back as the platform's own literal - {@code DontUse} - while the
     * request carries the constant name {@code DONT_USE}; those are compared on letters and digits
     * alone. Everything else is compared exactly as written.
     * </p>
     *
     * @param current what the object carries
     * @param requested what the request named
     * @return whether they are the same value
     */
    private static boolean sameValue(Object current, Object requested)
    {
        if (current == null || requested == null)
        {
            return current == null && requested == null;
        }
        String mine = String.valueOf(current);
        String theirs = String.valueOf(requested);
        if (current.getClass().isEnum())
        {
            return lettersAndDigits(mine).equalsIgnoreCase(lettersAndDigits(theirs));
        }
        return mine.equals(theirs);
    }

    /**
     * The string with everything that is not a letter or a digit removed.
     *
     * @param value the string
     * @return the reduced string
     */
    private static String lettersAndDigits(String value)
    {
        StringBuilder reduced = new StringBuilder(value.length());
        for (int at = 0; at < value.length(); at++)
        {
            char character = value.charAt(at);
            if (Character.isLetterOrDigit(character))
            {
                reduced.append(character);
            }
        }
        return reduced.toString();
    }

    /**
     * The argument name behind a reader name, for the message.
     *
     * @param readers the reader name, alternatives included
     * @return the property name as a caller writes it
     */
    private static String propertyLabel(String readers)
    {
        String first = readers.split("\\|")[0]; //$NON-NLS-1$
        String bare = first.startsWith("get") ? first.substring(3) : first; //$NON-NLS-1$
        if (bare.isEmpty())
        {
            return first;
        }
        return Character.toLowerCase(bare.charAt(0)) + bare.substring(1);
    }

    /**
     * Writes a service module, and never over a module that already carries code.
     * <p>
     * The directory is asked of the file system rather than of the workspace tree alone: the export
     * writes the service directory behind the workspace's back, so the tree answers that it is not
     * there, {@code create} then fails with "resource already exists", and the module never reaches
     * the disk. That is what left every service after the first one without a module.
     * </p>
     *
     * @param project the project
     * @param kindFolder the folder modules of this kind live in
     * @param name the service name
     * @param content the module text
     * @return the workspace path of the module, or <code>null</code> when a module with code in it
     *         was left alone
     * @throws CoreException when the directory or the file cannot be written
     */
    private static String writeServiceModule(IProject project, String kindFolder, String name,
        String content) throws CoreException
    {
        IFile moduleFile = serviceModuleFile(project, kindFolder, name);
        if (moduleFile.exists())
        {
            String existing = readText(moduleFile);
            if (existing == null || !existing.trim().isEmpty())
            {
                return null;
            }
        }
        // The stubs are written with \n for readability; the file gets whatever the module already
        // uses, or the configured delimiter when it is new.
        content = ru.aiedt.mcp.server.support.LineDelimiters.rewrite(content,
            ru.aiedt.mcp.server.support.LineDelimiters.of(moduleFile));
        byte[] bytes = content.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        java.io.ByteArrayInputStream stream = new java.io.ByteArrayInputStream(bytes);
        if (moduleFile.exists())
        {
            moduleFile.setContents(stream, true, true, null);
        }
        else
        {
            moduleFile.create(stream, true, null);
        }
        return moduleFile.getFullPath().toString();
    }

    /**
     * The module file of a service, with the directories on the way to it in place.
     *
     * @param project the project
     * @param kindFolder the folder modules of this kind live in
     * @param name the service name
     * @return the module file handle
     * @throws CoreException when a directory cannot be created
     */
    private static IFile serviceModuleFile(IProject project, String kindFolder, String name)
        throws CoreException
    {
        IFolder source = project.getFolder("src"); //$NON-NLS-1$
        if (!source.exists())
        {
            project.refreshLocal(IResource.DEPTH_ONE, null);
        }
        IContainer base = source.exists() ? source : project;
        IFolder kind = ensureFolder(base, kindFolder);
        IFolder serviceDirectory = ensureFolder(kind, name);
        return serviceDirectory.getFile("Module.bsl"); //$NON-NLS-1$
    }

    /**
     * The folder, brought into the workspace whether it was created by us or found on disk.
     *
     * @param parent the container it sits in
     * @param name the folder name
     * @return the folder, existing
     * @throws CoreException when it can be neither found nor created
     */
    private static IFolder ensureFolder(IContainer parent, String name) throws CoreException
    {
        IFolder folder = parent.getFolder(new Path(name));
        if (!folder.exists())
        {
            parent.refreshLocal(IResource.DEPTH_ONE, null);
        }
        if (folder.exists())
        {
            return folder;
        }
        try
        {
            folder.create(true, true, null);
        }
        catch (CoreException appearedMeanwhile)
        {
            parent.refreshLocal(IResource.DEPTH_ONE, null);
            if (!folder.exists())
            {
                throw appearedMeanwhile;
            }
        }
        return folder;
    }

    /**
     * The text of a file.
     *
     * @param file an existing file
     * @return its text, or <code>null</code> when it cannot be read - which counts as "has content",
     *         because a module nobody can read is not one to overwrite
     */
    private static String readText(IFile file)
    {
        try (java.io.InputStream stream = file.getContents())
        {
            return new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        catch (Exception unreadable)
        {
            Activator.logDebug("Reading " + file.getFullPath() + " failed: " + unreadable); //$NON-NLS-1$ //$NON-NLS-2$
            return null;
        }
    }
}
