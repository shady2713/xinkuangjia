package com.basicframework.framework.common.util;

import com.basicframework.framework.common.util.collection.CollectionUtils;
import com.basicframework.framework.common.util.http.HttpUtils;
import com.basicframework.framework.common.util.json.JsonUtils;
import com.basicframework.framework.common.util.validation.ValidationUtils;
import com.fasterxml.jackson.core.type.TypeReference;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证 {@code basic-framework-core} 公共基础工具类（{@link JsonUtils}、{@link HttpUtils}、
 * {@link ValidationUtils}、{@link CollectionUtils}）的常规路径与边界行为。
 *
 * @author shady
 */
class CoreUtilitiesTest {

    @Test
    void jsonUtilsSerializesDeserializesAndHandlesMalformedInputs() {
        SampleDto dto = new SampleDto("alice", 18);
        String json = JsonUtils.toJsonString(dto);
        assertThat(json).contains("\"name\":\"alice\"", "\"age\":18");
        assertThat(JsonUtils.toJsonPrettyString(dto)).contains("\n");
        assertThat(JsonUtils.toJsonByte(dto)).isNotEmpty();

        SampleDto parsed = JsonUtils.parseObject(json, SampleDto.class);
        assertThat(parsed.name()).isEqualTo("alice");
        assertThat(JsonUtils.parseObject("", SampleDto.class)).isNull();

        String nested = "{\"user\":{\"name\":\"bob\",\"age\":20}}";
        assertThat(JsonUtils.parseObject(nested, "user", SampleDto.class).name()).isEqualTo("bob");
        assertThat(JsonUtils.parseObject("", "user", SampleDto.class)).isNull();

        List<SampleDto> list = JsonUtils.parseArray("[" + json + "]", SampleDto.class);
        assertThat(list).hasSize(1);
        assertThat(JsonUtils.parseArray("", SampleDto.class)).isEmpty();
        assertThat(JsonUtils.parseObject(json, new TypeReference<Map<String, Object>>() {})).containsEntry("name", "alice");
        assertThat(JsonUtils.parseObject(json.getBytes(StandardCharsets.UTF_8), SampleDto.class).age()).isEqualTo(18);
        assertThat(JsonUtils.parseObject((byte[]) null, SampleDto.class)).isNull();
        assertThat(JsonUtils.parseTree(json).get("name").asText()).isEqualTo("alice");
        assertThat(JsonUtils.isJson(json)).isTrue();
        assertThat(JsonUtils.isJson("not-json")).isFalse();
        assertThat(JsonUtils.parseObjectQuietly(json, new TypeReference<SampleDto>() {})).isNotNull();
        assertThat(JsonUtils.parseObjectQuietly("{broken", new TypeReference<SampleDto>() {})).isNull();
        assertThatThrownBy(() -> JsonUtils.parseObject("{broken", SampleDto.class))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    void httpUtilsHandlesEncodingQueriesAppendAndBasicAuth() {
        assertThat(HttpUtils.decodeUtf8(HttpUtils.encodeUtf8("中文 a+b"))).isEqualTo("中文 a+b");
        assertThat(HttpUtils.replaceUrlQuery("https://example.test/api?a=1&b=2", "a", "9"))
                .contains("a=9").contains("b=2");
        assertThat(HttpUtils.removeUrlQuery("https://example.test/api?a=1#frag"))
                .isEqualTo("https://example.test/api");
        assertThat(HttpUtils.removeUrlQuery("https://example.test/api"))
                .isEqualTo("https://example.test/api");

        Map<String, String> query = new LinkedHashMap<>();
        query.put("code", "abc");
        assertThat(HttpUtils.append("https://example.test/cb", query, Map.of("code", "auth_code"), false))
                .isEqualTo("https://example.test/cb?auth_code=abc");
        assertThat(HttpUtils.append("https://example.test/cb#state=1", query, null, true))
                .isEqualTo("https://example.test/cb#state=1&code=abc");

        MockHttpServletRequest headerReq = new MockHttpServletRequest();
        String basic = Base64.getEncoder().encodeToString("clientA:secretA".getBytes(StandardCharsets.UTF_8));
        headerReq.addHeader("Authorization", "Basic " + basic);
        assertThat(HttpUtils.obtainBasicAuthorization(headerReq)).containsExactly("clientA", "secretA");

        MockHttpServletRequest paramReq = new MockHttpServletRequest();
        paramReq.setParameter("client_id", "clientB");
        paramReq.setParameter("client_secret", "secretB");
        assertThat(HttpUtils.obtainBasicAuthorization(paramReq)).containsExactly("clientB", "secretB");

        assertThat(HttpUtils.obtainBasicAuthorization(new MockHttpServletRequest())).isNull();
    }

    @Test
    void validationUtilsCoversFormatChecksAndBeanValidation() {
        assertThat(ValidationUtils.isMobile("13800138000")).isTrue();
        assertThat(ValidationUtils.isMobile("23800138000")).isFalse();
        assertThat(ValidationUtils.isURL("https://example.test/path?a=1")).isTrue();
        assertThat(ValidationUtils.isURL("javascript:alert(1)")).isFalse();
        assertThat(ValidationUtils.isXmlNCName("valid_Name-1")).isTrue();
        assertThat(ValidationUtils.isXmlNCName("1invalid")).isFalse();
        assertThat(ValidationUtils.isUsername("user_01")).isTrue();
        assertThat(ValidationUtils.isUsername("ab")).isFalse();
        assertThat(ValidationUtils.isEmail("user@example.test")).isTrue();
        assertThat(ValidationUtils.isEmail("bad-email")).isFalse();
        assertThat(ValidationUtils.isRealName("张三·测试")).isTrue();
        assertThat(ValidationUtils.isRealName("1")).isFalse();
        assertThat(ValidationUtils.isIdCard("11010519491231002X")).isTrue();
        assertThat(ValidationUtils.isIdCard("110105194912310021")).isFalse();
        assertThat(ValidationUtils.isIdCard("11010519991345002X")).isFalse();
        assertThat(ValidationUtils.isBankCardNo("4111111111111111")).isTrue();
        assertThat(ValidationUtils.isBankCardNo("4111111111111112")).isFalse();
        assertThat(ValidationUtils.isPercent("99.5")).isTrue();
        assertThat(ValidationUtils.isPercent("100.00")).isTrue();
        assertThat(ValidationUtils.isPercent("101")).isFalse();
        assertThat(ValidationUtils.isPercent(50.25)).isTrue();
        assertThat(ValidationUtils.isPercent((Number) null)).isFalse();
        assertThat(ValidationUtils.isQuantity(10)).isTrue();
        assertThat(ValidationUtils.isQuantity(-1)).isFalse();
        assertThat(ValidationUtils.isQuantity(1.5)).isFalse();
        assertThat(ValidationUtils.isQuantity(null)).isFalse();

        ValidationUtils.validate(new BeanSample("ok"));
        assertThatThrownBy(() -> ValidationUtils.validate(new BeanSample("")))
                .isInstanceOf(ConstraintViolationException.class);
    }

    @Test
    void collectionUtilsCoversConversionsMapsFindersAndFilters() {
        List<SampleDto> items = List.of(new SampleDto("a", 1), new SampleDto("b", 2));
        assertThat(CollectionUtils.containsAny("b", "a", "b")).isTrue();
        assertThat(CollectionUtils.containsAny("z", "a", "b")).isFalse();
        assertThat(CollectionUtils.filterList(items, d -> d.age() > 1)).hasSize(1);
        assertThat(CollectionUtils.filterList(List.of(), d -> true)).isEmpty();
        assertThat(CollectionUtils.convertList(new String[]{"x", "y"}, String::toUpperCase)).containsExactly("X", "Y");
        assertThat(CollectionUtils.convertList((String[]) null, String::toUpperCase)).isEmpty();
        assertThat(CollectionUtils.convertList(items, SampleDto::name)).containsExactly("a", "b");
        assertThat(CollectionUtils.convertList(items, SampleDto::name, d -> d.age() > 1)).containsExactly("b");
        assertThat(CollectionUtils.convertList(List.of(), Object::toString, x -> true)).isEmpty();
        assertThat(CollectionUtils.convertSet(List.of("a", "a", "b"))).containsExactlyInAnyOrder("a", "b");
        assertThat(CollectionUtils.convertSet(items, SampleDto::name)).containsExactlyInAnyOrder("a", "b");
        assertThat(CollectionUtils.convertSet(items, SampleDto::name, d -> d.age() == 1)).containsExactly("a");
        assertThat(CollectionUtils.convertSet(List.of(), Object::toString, x -> true)).isEmpty();
        java.util.function.Supplier<Map<String, SampleDto>> dtoMapSupplier = LinkedHashMap::new;
        java.util.function.Supplier<Map<String, Integer>> ageMapSupplier = LinkedHashMap::new;
        assertThat(CollectionUtils.convertMap(items, SampleDto::name)).containsKeys("a", "b");
        assertThat(CollectionUtils.convertMap(items, SampleDto::name, dtoMapSupplier)).containsKeys("a", "b");
        assertThat(CollectionUtils.convertMap(items, SampleDto::name, SampleDto::age)).containsEntry("b", 2);
        assertThat(CollectionUtils.convertMap(items, SampleDto::name, SampleDto::age, ageMapSupplier))
                .containsEntry("a", 1);
        assertThat(CollectionUtils.convertMap(
                List.of(new SampleDto("a", 1), new SampleDto("a", 3)), SampleDto::name, SampleDto::age, Integer::sum))
                .containsEntry("a", 4);
        assertThat(CollectionUtils.convertMap(List.<SampleDto>of(), SampleDto::name)).isEmpty();
        assertThat(CollectionUtils.convertMap(List.<SampleDto>of(), SampleDto::name, dtoMapSupplier)).isEmpty();
        assertThat(CollectionUtils.convertMap(List.<SampleDto>of(), SampleDto::name, SampleDto::age)).isEmpty();
        assertThat(CollectionUtils.convertMap(List.<SampleDto>of(), SampleDto::name, SampleDto::age, Integer::sum))
                .isEmpty();
        assertThat(CollectionUtils.convertMap(List.<SampleDto>of(), SampleDto::name, SampleDto::age, ageMapSupplier))
                .isEmpty();
        assertThat(CollectionUtils.findFirst(items, d -> d.age() == 2)).isEqualTo(new SampleDto("b", 2));
        assertThat(CollectionUtils.findFirst(items, d -> d.age() == 2, SampleDto::name)).isEqualTo("b");
        assertThat(CollectionUtils.findFirst(List.<SampleDto>of(), d -> true, SampleDto::name)).isNull();
        java.util.ArrayList<String> mutable = new java.util.ArrayList<>();
        CollectionUtils.addIfNotNull(mutable, null);
        CollectionUtils.addIfNotNull(mutable, "ok");
        assertThat(mutable).containsExactly("ok");
        assertThat(CollectionUtils.singleton(null)).isEmpty();
        assertThat(CollectionUtils.singleton("x")).containsExactly("x");
    }

    private record SampleDto(String name, int age) {
    }

    private static final class BeanSample {
        @NotBlank
        private final String value;

        private BeanSample(String value) {
            this.value = value;
        }
    }
}
