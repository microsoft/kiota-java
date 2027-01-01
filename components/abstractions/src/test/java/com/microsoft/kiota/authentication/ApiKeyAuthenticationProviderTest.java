package com.microsoft.kiota.authentication;

import static org.junit.jupiter.api.Assertions.*;

import com.microsoft.kiota.RequestInformation;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.HashSet;

public class ApiKeyAuthenticationProviderTest {
    private static <T> T nullValue() {
        return java.util.Collections.<String, T>emptyMap().get("missing");
    }

    @Test
    void DefensivePrograming() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new ApiKeyAuthenticationProvider(
                                "", "paramName", ApiKeyLocation.QUERY_PARAMETER));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ApiKeyAuthenticationProvider("key", "", ApiKeyLocation.QUERY_PARAMETER));

        var value =
                new ApiKeyAuthenticationProvider("key", "param", ApiKeyLocation.QUERY_PARAMETER);
        assertThrows(
                NullPointerException.class,
                () -> value.authenticateRequest(nullValue(), nullValue()));
    }

    @Test
    void AddsInQueryParameter() throws IllegalStateException, URISyntaxException {
        var value =
                new ApiKeyAuthenticationProvider("key", "param", ApiKeyLocation.QUERY_PARAMETER);
        var request =
                new RequestInformation() {
                    {
                        urlTemplate = "https://localhost{?param1}";
                    }
                };
        value.authenticateRequest(request, null);
        assertEquals("https://localhost?param=key", request.getUri().toString());
    }

    @Test
    void AddsInQueryParameterWithOtherParameters()
            throws IllegalStateException, URISyntaxException {
        var value =
                new ApiKeyAuthenticationProvider("key", "param", ApiKeyLocation.QUERY_PARAMETER);
        var request =
                new RequestInformation() {
                    {
                        urlTemplate = "https://localhost{?param1}";
                    }
                };
        request.addQueryParameter("param1", "value1");
        value.authenticateRequest(request, null);
        assertNull(request.headers.get("param"));
        assertEquals("https://localhost?param1=value1&param=key", request.getUri().toString());
    }

    @Test
    void AddsInHeaders() throws IllegalStateException, URISyntaxException {
        var value = new ApiKeyAuthenticationProvider("key", "param", ApiKeyLocation.HEADER);
        var request =
                new RequestInformation() {
                    {
                        urlTemplate = "https://localhost{?param1}";
                    }
                };
        value.authenticateRequest(request, null);
        assertEquals(
                new HashSet<String>() {
                    {
                        add("key");
                    }
                },
                request.headers.get("param"));
        assertEquals("https://localhost", request.getUri().toString());
    }

    @Test
    void PreservesPercentEncodedUriComponentsAndEmptyQuery()
            throws IllegalStateException, URISyntaxException {
        var provider =
                new ApiKeyAuthenticationProvider("key", "param", ApiKeyLocation.QUERY_PARAMETER);
        var encodedRequest = new RequestInformation();
        encodedRequest.setUri(new URI("https://localhost/my%20path?filter=a%26b#frag%201"));
        provider.authenticateRequest(encodedRequest, null);
        assertEquals(
                "https://localhost/my%20path?filter=a%26b&param=key#frag%201",
                encodedRequest.getUri().toString());

        var trailingQuestionRequest = new RequestInformation();
        trailingQuestionRequest.setUri(new URI("https://localhost/items?"));
        provider.authenticateRequest(trailingQuestionRequest, null);
        assertEquals(
                "https://localhost/items?param=key", trailingQuestionRequest.getUri().toString());
    }

    @Test
    void EncodesSpecialCharactersInQueryParameterNameAndValue()
            throws IllegalStateException, URISyntaxException {
        var provider =
                new ApiKeyAuthenticationProvider(
                        "a&b=c+d e#f", "api key+1", ApiKeyLocation.QUERY_PARAMETER);
        var request = new RequestInformation();
        request.setUri(new URI("https://localhost/items?existing=1"));
        provider.authenticateRequest(request, null);
        assertEquals(
                "https://localhost/items?existing=1&api%20key%2B1=a%26b%3Dc%2Bd%20e%23f",
                request.getUri().toString());
    }

    @Test
    void HeaderModeAndDisallowedHostsDoNotModifyUri()
            throws IllegalStateException, URISyntaxException {
        var headerProvider =
                new ApiKeyAuthenticationProvider("a&b=c+d", "X-Api-Key", ApiKeyLocation.HEADER);
        var headerRequest = new RequestInformation();
        headerRequest.setUri(new URI("https://localhost/items?existing=1"));
        headerProvider.authenticateRequest(headerRequest, null);
        assertEquals("https://localhost/items?existing=1", headerRequest.getUri().toString());
        assertEquals("a&b=c+d", headerRequest.headers.get("X-Api-Key").iterator().next());

        var restrictedProvider =
                new ApiKeyAuthenticationProvider(
                        "secret", "param", ApiKeyLocation.QUERY_PARAMETER, "allowed.example.com");
        var disallowedRequest = new RequestInformation();
        disallowedRequest.setUri(new URI("https://other.example.com/items?existing=1"));
        restrictedProvider.authenticateRequest(disallowedRequest, null);
        assertEquals(
                "https://other.example.com/items?existing=1",
                disallowedRequest.getUri().toString());
    }
}
