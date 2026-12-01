package com.basicframework.module.infra.framework.file.core.client.s3;

import com.basicframework.module.infra.framework.file.core.client.FileContentStream;
import com.basicframework.module.infra.framework.file.core.client.FileObjectPage;
import com.basicframework.module.infra.framework.file.core.client.FileObjectStat;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CommonPrefix;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 验证 {@link S3FileClient} 的对象读写、分页容错、预签名边界、区域解析与资源关闭逻辑。
 *
 * @author shady
 */
@ExtendWith(MockitoExtension.class)
class S3FileClientTest {

    @Mock
    private S3Client s3Client;
    @Mock
    private S3Presigner s3Presigner;

    private S3FileClientConfig config;
    private S3FileClient client;

    @BeforeEach
    void setUp() {
        config = new S3FileClientConfig();
        config.setEndpoint("oss-cn-hangzhou.aliyuncs.com");
        config.setBucket("demo-bucket");
        config.setDomain("https://cdn.example.test");
        config.setAccessKey("ak");
        config.setAccessSecret("sk");
        config.setEnablePublicAccess(true);
        client = new S3FileClient(1L, config);
        ReflectionTestUtils.setField(client, "client", s3Client);
        ReflectionTestUtils.setField(client, "presigner", s3Presigner);
    }

    @Test
    void handlesUploadDownloadOpenCopyDeleteAndStat() throws Exception {
        byte[] payload = "hello-s3".getBytes(StandardCharsets.UTF_8);
        String url = client.upload(payload, "docs/a b.txt", "text/plain");
        assertThat(url).isEqualTo("https://cdn.example.test/docs/a%20b.txt");
        verify(s3Client).putObject(any(PutObjectRequest.class), any(RequestBody.class));

        when(s3Client.headObject(any(HeadObjectRequest.class)))
                .thenReturn(HeadObjectResponse.builder().contentLength(8L).contentType("text/plain").build());
        FileObjectStat stat = client.statObject("docs/a.txt");
        assertThat(stat).isEqualTo(new FileObjectStat(8L, "text/plain"));

        when(s3Client.headObject(any(HeadObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().message("missing").build());
        assertThat(client.statObject("docs/missing.txt")).isNull();

        when(s3Client.headObject(any(HeadObjectRequest.class)))
                .thenThrow(S3Exception.builder().statusCode(404).message("not found").build());
        assertThat(client.statObject("docs/missing404.txt")).isNull();

        ResponseInputStream<GetObjectResponse> getStream = new ResponseInputStream<>(
                GetObjectResponse.builder().contentLength(8L).build(),
                AbortableInputStream.create(new ByteArrayInputStream(payload)));
        when(s3Client.getObject(any(GetObjectRequest.class))).thenReturn(getStream);
        assertThat(client.getContent("docs/a.txt")).isEqualTo(payload);

        ResponseInputStream<GetObjectResponse> openStream = new ResponseInputStream<>(
                GetObjectResponse.builder().contentLength(8L).build(),
                AbortableInputStream.create(new ByteArrayInputStream(payload)));
        when(s3Client.getObject(any(GetObjectRequest.class))).thenReturn(openStream);
        try (FileContentStream opened = client.openContent("docs/a.txt")) {
            assertThat(opened).isNotNull();
            assertThat(opened.contentLength()).isEqualTo(8L);
            assertThat(opened.inputStream().readAllBytes()).isEqualTo(payload);
        }

        when(s3Client.getObject(any(GetObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().message("missing").build());
        assertThat(client.openContentStream("docs/absent.txt")).isNull();

        String copiedUrl = client.copy("docs/a.txt", "docs/b.txt", "text/plain");
        assertThat(copiedUrl).isEqualTo("https://cdn.example.test/docs/b.txt");
        verify(s3Client).copyObject(any(CopyObjectRequest.class));

        client.delete("docs/b.txt");
        verify(s3Client).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void listsObjectsPrefixesDeletesByPrefixAndRejectsCorruptPagination() {
        ListObjectsV2Response page1 = ListObjectsV2Response.builder()
                .isTruncated(true)
                .nextContinuationToken("tok-2")
                .contents(S3Object.builder().key("a.png").size(100L).build())
                .build();
        when(s3Client.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(page1);
        FileObjectPage page = client.listObjects(null);
        assertThat(page.objects()).hasSize(1);
        assertThat(page.nextToken()).isEqualTo("tok-2");

        // 截断却无游标或游标重复时必须失败拒绝
        ListObjectsV2Response badCursor = ListObjectsV2Response.builder()
                .isTruncated(true)
                .nextContinuationToken("same-tok")
                .contents(List.of())
                .build();
        when(s3Client.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(badCursor);
        assertThatThrownBy(() -> client.listObjects("same-tok"))
                .isInstanceOf(IllegalStateException.class);

        ListObjectsV2Response badSize = ListObjectsV2Response.builder()
                .isTruncated(false)
                .contents(S3Object.builder().key("bad.png").size(-1L).build())
                .build();
        when(s3Client.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(badSize);
        assertThatThrownBy(() -> client.listObjects(null))
                .isInstanceOf(IllegalStateException.class);

        when(s3Client.listObjectsV2(any(ListObjectsV2Request.class)))
                .thenReturn(ListObjectsV2Response.builder()
                        .commonPrefixes(CommonPrefix.builder().prefix("2026/").build())
                        .contents(S3Object.builder().key("2026/a.png").size(10L).build(),
                                S3Object.builder().key("2026/b.png").size(20L).build())
                        .build());
        assertThat(client.listPrefixes("2026/", "/")).containsExactly("2026/");
        assertThat(client.deletePrefix("2026/")).isEqualTo(2);
        verify(s3Client, times(2)).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void signsPutAndPrivateGetUrlsAndResolvesEndpointsAndRegions() throws Exception {
        PresignedPutObjectRequest putSigned = mock(PresignedPutObjectRequest.class);
        when(putSigned.url()).thenReturn(new URL("https://oss.example.test/put?sig=1"));
        when(s3Presigner.presignPutObject(any(PutObjectPresignRequest.class))).thenReturn(putSigned);
        assertThat(client.presignPutUrl("2026/a.png")).isEqualTo("https://oss.example.test/put?sig=1");
        assertThat(client.presignPutUrl("2026/a.png", "image/png")).isEqualTo("https://oss.example.test/put?sig=1");

        PresignedGetObjectRequest getSigned = mock(PresignedGetObjectRequest.class);
        when(getSigned.url()).thenReturn(new URL("https://oss.example.test/get?sig=2"));
        when(s3Presigner.presignGetObject(any(GetObjectPresignRequest.class))).thenReturn(getSigned);

        // 公开桶非 private 路径返回稳定 URL；private 路径强制签名
        assertThat(client.presignGetUrl("https://cdn.example.test/docs/a+b.png?foo=1", 120))
                .isEqualTo("https://cdn.example.test/docs/a+b.png");
        assertThat(client.presignGetUrl("private/secret.pdf", 120))
                .isEqualTo("https://oss.example.test/get?sig=2");
        assertThat(client.presignPrivateGetUrl("docs/a.png", null))
                .isEqualTo("https://oss.example.test/get?sig=2");

        // path-style 与 signingEndpoint 解析
        config.setEnablePathStyleAccess(true);
        config.setDomain("https://files.example.test/demo-bucket");
        assertThat(client.resolvePresignerEndpoint(URI.create("http://minio:9000")))
                .isEqualTo(URI.create("https://files.example.test"));

        config.setSigningEndpoint("https://sign.example.test/");
        assertThat(client.resolvePresignerEndpoint(URI.create("http://minio:9000")))
                .isEqualTo(URI.create("https://sign.example.test"));

        config.setSigningEndpoint("https://sign.example.test/subpath");
        assertThatThrownBy(() -> client.resolvePresignerEndpoint(URI.create("http://minio:9000")))
                .isInstanceOf(IllegalArgumentException.class);

        // 区域解析覆盖 AWS / Aliyun / Tencent / fallback
        config.setRegion(null);
        config.setEndpoint("https://s3.us-west-2.amazonaws.com");
        assertThat((String) ReflectionTestUtils.invokeMethod(client, "resolveRegion")).isEqualTo("us-west-2");
        config.setEndpoint("oss-cn-beijing.aliyuncs.com");
        assertThat((String) ReflectionTestUtils.invokeMethod(client, "resolveRegion")).isEqualTo("cn-beijing");
        config.setEndpoint("cos.ap-shanghai.myqcloud.com");
        assertThat((String) ReflectionTestUtils.invokeMethod(client, "resolveRegion")).isEqualTo("ap-shanghai");
        config.setEndpoint("http://127.0.0.1:9000");
        assertThat((String) ReflectionTestUtils.invokeMethod(client, "resolveRegion")).isEqualTo("us-east-1");

        client.close();
        verify(s3Client).close();
        verify(s3Presigner).close();
    }
}
