package com.basicframework.module.infra.controller.admin.file;

import cn.hutool.core.util.StrUtil;
import cn.hutool.core.util.URLUtil;
import com.basicframework.framework.common.pojo.CommonResult;
import com.basicframework.framework.common.pojo.PageResult;
import com.basicframework.framework.common.util.object.BeanUtils;

import com.basicframework.module.infra.controller.admin.file.vo.file.FileCreateReqVO;
import com.basicframework.module.infra.controller.admin.file.vo.file.FilePageReqVO;
import com.basicframework.module.infra.controller.admin.file.vo.file.FilePresignedUrlRespVO;
import com.basicframework.module.infra.controller.admin.file.vo.file.FileRespVO;
import com.basicframework.module.infra.controller.admin.file.vo.file.FileUploadReqVO;
import com.basicframework.module.infra.dal.dataobject.file.FileDO;
import com.basicframework.module.infra.framework.file.core.client.FileContentStream;
import com.basicframework.module.infra.framework.file.core.utils.FilePathUtils;
import com.basicframework.module.infra.service.file.FileService;
import com.google.common.annotations.VisibleForTesting;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.Parameters;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static com.basicframework.framework.common.exception.util.ServiceExceptionUtil.exception;
import static com.basicframework.framework.common.pojo.CommonResult.success;
import static com.basicframework.module.infra.enums.ErrorCodeConstants.FILE_TOO_LARGE;
import static com.basicframework.module.infra.framework.file.core.utils.FileTypeUtils.writeAttachment;

/**
 * 管理后台文件接口。
 *
 * <p>上传和登记沿用管理端登录边界，删除操作使用文件删除权限；公开读取只允许按完整对象路径获取单个文件。</p>
 *
 * @author shady
 */
@Tag(name = "管理后台 - 文件存储")
@RestController
@RequestMapping("/infra/file")
@Validated
@Slf4j
public class FileController {

    /** 管理端单次批量删除上限。 */
    private static final int MAX_BATCH_DELETE_SIZE = 100;

    /** 单文件上限，与 application.yaml 的 multipart 及前端 nginx 上传上限对齐。 */
    static final long MAX_UPLOAD_BYTES = FilePathUtils.MAX_UPLOAD_BYTES;

    /** 有界读取上传流时使用的缓冲区大小。 */
    private static final int UPLOAD_READ_BUFFER_SIZE = 8 * 1024;

    /** 文件业务服务。 */
    @Resource
    private FileService fileService;

    /**
     * 上传文件并登记文件元数据。
     *
     * @param uploadReqVO 上传文件及目标目录
     * @return 文件长期访问地址
     * @throws Exception 文件读取或对象存储上传失败时抛出
     */
    @PostMapping("/upload")
    @PreAuthorize("isAuthenticated()")
    @com.basicframework.framework.ratelimit.core.annotation.RateLimit(
            count = 60, windowSeconds = 60, keyPrefix = "file-upload",
            keyType = com.basicframework.framework.ratelimit.core.annotation.RateLimitKeyType.USER)
    @Operation(summary = "上传文件", description = "模式一：后端上传文件")
    @Parameter(name = "file", description = "文件附件", required = true,
            schema = @Schema(type = "string", format = "binary"))
    public CommonResult<String> uploadFile(@Valid FileUploadReqVO uploadReqVO) throws Exception {
        MultipartFile file = uploadReqVO.getFile();
        // 先按容器声明的文件大小拒绝明显超限内容，避免为超大文件分配读取缓冲。
        if (file.getSize() > MAX_UPLOAD_BYTES) {
            throw exception(FILE_TOO_LARGE);
        }
        byte[] content;
        // 流式读取仍按同一上限计数，不能只依赖可被调用方声明的 getSize()。
        try (InputStream input = file.getInputStream()) {
            content = readBytesWithLimit(input, MAX_UPLOAD_BYTES);
        }
        return success(fileService.createFile(content, file.getOriginalFilename(),
                uploadReqVO.getDirectory(), file.getContentType()));
    }

    /**
     * 按上限读取上传内容，实际字节数超限时立即失败，避免整文件无界进入堆内存。
     *
     * @param input 上传内容流，由调用方负责关闭
     * @param maxBytes 允许读取的最大字节数，必须为非负数
     * @return 完整文件内容
     * @throws IOException 读取输入流失败时抛出
     * @throws com.basicframework.framework.common.exception.ServiceException 实际内容超过上限时抛出
     */
    @VisibleForTesting
    static byte[] readBytesWithLimit(InputStream input, long maxBytes) throws IOException {
        if (maxBytes < 0) {
            throw new IllegalArgumentException("maxBytes 不能为负数");
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[UPLOAD_READ_BUFFER_SIZE];
        long total = 0;
        int read;
        while ((read = input.read(buffer)) != -1) {
            total += read;
            if (total > maxBytes) {
                throw exception(FILE_TOO_LARGE);
            }
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }

    /**
     * 生成前端直传对象存储所需的预签名地址。
     *
     * @param name 文件名称
     * @param directory 目标目录；为空时写入默认日期目录
     * @return 上传地址、访问地址和对象路径
     */
    @GetMapping("/presigned-url")
    @PreAuthorize("isAuthenticated()")
    @com.basicframework.framework.ratelimit.core.annotation.RateLimit(
            count = 60, windowSeconds = 60, keyPrefix = "file-presign",
            keyType = com.basicframework.framework.ratelimit.core.annotation.RateLimitKeyType.USER)
    @Operation(summary = "获取文件预签名地址（上传）", description = "模式二：前端直传对象存储")
    @Parameters({
            @Parameter(name = "name", description = "文件名称", required = true),
            @Parameter(name = "directory", description = "文件目录")
    })
    public CommonResult<FilePresignedUrlRespVO> getFilePresignedUrl(
            @RequestParam("name") @NotBlank(message = "文件名不能为空")
            @Size(max = FilePathUtils.MAX_FILE_NAME_LENGTH, message = "文件名长度不能超过 {max} 个字符") String name,
            @RequestParam(value = "directory", required = false)
            @Size(max = FilePathUtils.MAX_DIRECTORY_LENGTH, message = "文件目录长度不能超过 {max} 个字符")
            String directory) {
        return success(fileService.presignPutUrl(name, directory));
    }

    /**
     * 登记已经通过预签名地址上传的文件。
     *
     * @param createReqVO 文件对象路径和元数据
     * @return 文件记录编号
     */
    @PostMapping("/create")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "创建文件", description = "模式二：配合 presigned-url 登记已上传文件元数据")
    public CommonResult<Long> createFile(@Valid @RequestBody FileCreateReqVO createReqVO) {
        return success(fileService.createFile(createReqVO));
    }

    /**
     * 查询文件元数据。
     *
     * @param id 文件记录编号
     * @return 文件元数据
     */
    @GetMapping("/get")
    @Operation(summary = "获得文件")
    @Parameter(name = "id", description = "编号", required = true)
    @PreAuthorize("@ss.hasPermission('infra:file:query')")
    public CommonResult<FileRespVO> getFile(@RequestParam("id") Long id) {
        return success(BeanUtils.toBean(fileService.getFile(id), FileRespVO.class, this::applyFileVisibility));
    }

    /**
     * 删除单个文件及其对象存储内容。
     *
     * @param id 文件记录编号
     * @return 删除成功标记
     * @throws Exception 对象存储删除失败时抛出
     */
    @DeleteMapping("/delete")
    @Operation(summary = "删除文件")
    @Parameter(name = "id", description = "编号", required = true)
    @PreAuthorize("@ss.hasPermission('infra:file:delete')")
    public CommonResult<Boolean> deleteFile(@RequestParam("id") Long id) throws Exception {
        fileService.deleteFile(id);
        return success(true);
    }

    /**
     * 批量删除文件及其对象存储内容。
     *
     * @param ids 文件记录编号列表，单次最多 100 条
     * @return 删除成功标记
     * @throws Exception 任一对象存储删除失败时抛出
     */
    @DeleteMapping("/delete-list")
    @Operation(summary = "批量删除文件")
    @Parameter(name = "ids", description = "编号列表", required = true)
    @PreAuthorize("@ss.hasPermission('infra:file:delete')")
    public CommonResult<Boolean> deleteFileList(
            @RequestParam("ids") @NotEmpty(message = "文件编号列表不能为空")
            @Size(max = MAX_BATCH_DELETE_SIZE, message = "单次最多删除 100 个文件") List<Long> ids)
            throws Exception {
        fileService.deleteFileList(ids);
        return success(true);
    }

    /**
     * 按对象路径读取公开资源内容。
     *
     * <p>公开资源允许匿名按完整相对路径读取；私有附件（位于 {@code private/} 前缀或存储处于私有模式）
     * 严禁走匿名公开入口，固定返回 403，须通过已认证的私有附件接口获取。</p>
     *
     * @param request HTTP 请求，用于提取对象路径
     * @param response HTTP 响应，用于写入文件内容
     * @throws Exception 对象存储读取或响应写入失败时抛出
     */
    @GetMapping("/content/**")
    @PermitAll
    @com.basicframework.framework.ratelimit.core.annotation.RateLimit(
            count = 120, windowSeconds = 60, keyPrefix = "file-content",
            keyType = com.basicframework.framework.ratelimit.core.annotation.RateLimitKeyType.IP)
    @Operation(summary = "下载公开文件")
    public void getFileContent(HttpServletRequest request,
                               HttpServletResponse response) throws Exception {
        // 获取请求的路径
        String path = StrUtil.subAfter(request.getRequestURI(), "/content/", false);
        if (StrUtil.isEmpty(path)) {
            // 读取原始查询值，与旧路径入口共用单次解码和校验。普通路径 URL 始终优先。
            String query = request.getQueryString();
            String prefix = FilePathUtils.PUBLIC_FILE_KEY_QUERY_PREFIX;
            if (query == null || !query.startsWith(prefix) || query.indexOf('&') >= 0) {
                response.setStatus(HttpStatus.NOT_FOUND.value());
                return;
            }
            path = query.substring(prefix.length());
        }
        // URL 解码以支持包含中文字符的相对对象路径。
        path = URLUtil.decode(path, StandardCharsets.UTF_8, false);
        if (!FilePathUtils.isObjectPathValid(path)) {
            response.setStatus(HttpStatus.NOT_FOUND.value());
            return;
        }
        if (fileService.isPrivateObject(path)) {
            response.setStatus(HttpStatus.FORBIDDEN.value());
            return;
        }

        // 流式读取内容，校验元数据未软删除且透传 Content-Length 与 Range 断点续传头。
        try (FileContentStream content = fileService.openFileContent(path)) {
            if (content == null) {
                log.warn("[getFileContent][path({}) 文件不存在或已删除]", path);
                response.setStatus(HttpStatus.NOT_FOUND.value());
                return;
            }
            writeAttachment(response, path, content.inputStream(), content.contentLength(),
                    request.getHeader("Range"));
        }
    }

    /**
     * 校验私有附件对象级授权后，签发受契约约束（60~3600 秒，默认 900 秒）的临时读取预签名地址。
     *
     * @param id 文件记录编号
     * @param expirationSeconds 可选临时地址有效期（秒）
     * @return 限时临时读取地址
     */
    @GetMapping("/private/presigned-get-url")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "获取私有附件限时读取地址")
    @Parameters({
            @Parameter(name = "id", description = "文件编号", required = true),
            @Parameter(name = "expirationSeconds", description = "临时地址有效期（秒，60~3600，默认 900）")
    })
    public CommonResult<String> getPrivateFilePresignedUrl(
            @RequestParam("id") Long id,
            @RequestParam(value = "expirationSeconds", required = false)
            @Min(value = FilePathUtils.MIN_PRESIGN_GET_EXPIRATION_SECONDS, message = "临时地址有效期不能小于 60 秒")
            @Max(value = FilePathUtils.MAX_PRESIGN_GET_EXPIRATION_SECONDS, message = "临时地址有效期不能大于 3600 秒")
            Integer expirationSeconds) {
        return success(fileService.presignPrivateGetUrl(id, expirationSeconds));
    }

    /**
     * 校验私有附件对象级授权后，以流式方式下载单个私有附件。
     *
     * @param id 文件记录编号
     * @param request HTTP 请求，用于透传 Range 请求头
     * @param response HTTP 响应，用于输出附件内容
     * @throws Exception 存储读取或响应输出失败时抛出
     */
    @GetMapping("/private/content")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "下载私有附件")
    @Parameter(name = "id", description = "文件编号", required = true)
    public void getPrivateFileContent(@RequestParam("id") Long id,
                                      HttpServletRequest request,
                                      HttpServletResponse response) throws Exception {
        FileDO file = fileService.getAuthorizedPrivateFile(id);
        try (FileContentStream content = fileService.openAuthorizedPrivateFileContent(file)) {
            if (content == null) {
                response.setStatus(HttpStatus.NOT_FOUND.value());
                return;
            }
            writeAttachment(response, file.getPath(), content.inputStream(), content.contentLength(),
                    request.getHeader("Range"));
        }
    }

    /**
     * 分页查询文件元数据。
     *
     * @param pageVO 分页查询条件
     * @return 文件分页结果
     */
    @GetMapping("/page")
    @Operation(summary = "获得文件分页")
    @PreAuthorize("@ss.hasPermission('infra:file:query')")
    public CommonResult<PageResult<FileRespVO>> getFilePage(@Valid FilePageReqVO pageVO) {
        PageResult<FileDO> pageResult = fileService.getFilePage(pageVO);
        return success(BeanUtils.toBean(pageResult, FileRespVO.class, this::applyFileVisibility));
    }

    /**
     * Derives visibility on the server (provider and legacy keys) and blanks the url of private files on the VO only.
     */
    private void applyFileVisibility(FileRespVO file) {
        boolean privateFile = fileService.isPrivateObject(file.getPath());
        file.setPrivateFile(privateFile);
        if (privateFile) {
            file.setUrl(StrUtil.EMPTY);
        }
    }

}
