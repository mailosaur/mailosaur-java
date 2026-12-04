package com.mailosaur;

import com.google.api.client.http.LowLevelHttpRequest;
import com.google.api.client.http.LowLevelHttpResponse;
import com.google.api.client.testing.http.MockHttpTransport;
import com.google.api.client.testing.http.MockLowLevelHttpRequest;
import com.google.api.client.testing.http.MockLowLevelHttpResponse;
import com.mailosaur.models.MessageListResult;
import com.mailosaur.models.MessageSearchParams;
import com.mailosaur.models.MessageSummary;
import com.mailosaur.models.SearchCriteria;
import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.Assert.*;

public class PollingTest {
    private static final int MAX_REQUESTS = 20;
    private static final byte[] IMAGE = { (byte) 0x89, 'P', 'N', 'G' };
    private static final SearchCriteria CRITERIA = new SearchCriteria().withSentTo("test@abcd1234.mailosaur.net");

    private final List<Long> waits = new ArrayList<>();
    private long now;
    private int requests;

    private interface Reply {
        MockLowLevelHttpResponse create();
    }

    @Test
    public void searchWaits1000MsWhenThereIsNoDelayHeader() throws IOException, MailosaurException {
        MessageListResult result = stubClient(empty(null), match(null)).messages().search(params(60000), CRITERIA);

        assertEquals(Arrays.asList(1000L), waits);
        assertEquals(2, requests);
        assertEquals(Arrays.asList("match-id"), ids(result));
    }

    @Test
    public void searchUsesEachListedDelayInTurnThenRepeatsTheLast() throws IOException, MailosaurException {
        String delay = "1000,2000,3000";
        MessageListResult result = stubClient(empty(delay), empty(delay), empty(delay), empty(delay), match(delay))
            .messages().search(params(60000), CRITERIA);

        assertEquals(Arrays.asList(1000L, 2000L, 3000L, 3000L), waits);
        assertEquals(5, requests);
        assertEquals(Arrays.asList("match-id"), ids(result));
    }

    @Test
    public void searchTreatsADelayThatIsNotANumberAs1000Ms() throws IOException, MailosaurException {
        String delay = "abc,,+500,-500,1500";
        MessageListResult result = stubClient(empty(delay), empty(delay), empty(delay), empty(delay), empty(delay), match(delay))
            .messages().search(params(60000), CRITERIA);

        assertEquals(Arrays.asList(1000L, 1000L, 1000L, 1000L, 1500L), waits);
        assertEquals(6, requests);
        assertEquals(Arrays.asList("match-id"), ids(result));
    }

    @Test
    public void searchReadsTheDelayFromTheLatestResponse() throws IOException, MailosaurException {
        MessageListResult result = stubClient(empty("500"), empty("1500"), match(null))
            .messages().search(params(60000), CRITERIA);

        assertEquals(Arrays.asList(500L, 1500L), waits);
        assertEquals(3, requests);
        assertEquals(Arrays.asList("match-id"), ids(result));
    }

    @Test
    public void searchThrowsATimeoutErrorWhenNothingMatchesInTime() {
        // 700 + 1500 would pass the 2000 ms timeout, so polling stops. Counting elapsed
        // time in whole seconds, or checking only after the timeout has passed, would wait again.
        final MailosaurClient client = stubClient(empty("700,1500"));

        MailosaurException error = assertThrows(MailosaurException.class,
            () -> client.messages().search(params(2000), CRITERIA));

        assertEquals(Arrays.asList(700L), waits);
        assertEquals(2, requests);
        assertEquals("search_timeout", error.errorType());
    }

    @Test
    public void previewWaits1000MsWhenThereIsNoDelayHeader() throws IOException, MailosaurException {
        byte[] bytes = stubClient(pending(null), ready(null)).files().getPreview("preview-id");

        assertEquals(Arrays.asList(1000L), waits);
        assertEquals(2, requests);
        assertArrayEquals(IMAGE, bytes);
    }

    @Test
    public void previewUsesEachListedDelayInTurnThenRepeatsTheLast() throws IOException, MailosaurException {
        String delay = "1000,2000,3000";
        byte[] bytes = stubClient(pending(delay), pending(delay), pending(delay), pending(delay), ready(delay))
            .files().getPreview("preview-id");

        assertEquals(Arrays.asList(1000L, 2000L, 3000L, 3000L), waits);
        assertEquals(5, requests);
        assertArrayEquals(IMAGE, bytes);
    }

    @Test
    public void previewReadsTheDelayFromTheLatestResponse() throws IOException, MailosaurException {
        byte[] bytes = stubClient(pending("500"), pending("1500"), ready(null)).files().getPreview("preview-id");

        assertEquals(Arrays.asList(500L, 1500L), waits);
        assertEquals(3, requests);
        assertArrayEquals(IMAGE, bytes);
    }

    @Test
    public void previewThrowsATimeoutErrorWhenThePreviewIsNotReadyInTime() {
        // 60700 + 59500 would pass the fixed 120 s preview timeout, so polling stops. Counting elapsed
        // time in whole seconds, or checking only after the timeout has passed, would wait again.
        final MailosaurClient client = stubClient(pending("60700,59500"));

        MailosaurException error = assertThrows(MailosaurException.class,
            () -> client.files().getPreview("preview-id"));

        assertEquals(Arrays.asList(60700L), waits);
        assertEquals(2, requests);
        assertEquals("preview_timeout", error.errorType());
    }

    private MailosaurClient stubClient(final Reply... replies) {
        MockHttpTransport transport = new MockHttpTransport() {
            @Override
            public LowLevelHttpRequest buildRequest(String method, String url) {
                return new MockLowLevelHttpRequest(url) {
                    @Override
                    public LowLevelHttpResponse execute() {
                        requests++;
                        if (requests > MAX_REQUESTS) {
                            fail("The client sent more than " + MAX_REQUESTS + " requests, so polling never stopped");
                        }
                        return replies[Math.min(requests, replies.length) - 1].create();
                    }
                };
            }
        };

        MailosaurClient client = new MailosaurClient("placeholder-api-key", null, transport);
        client.sleeper = millis -> {
            waits.add(millis);
            now += millis;
        };
        client.clock = () -> now;
        return client;
    }

    private static List<String> ids(MessageListResult result) {
        return result.items().stream().map(MessageSummary::id).collect(Collectors.toList());
    }

    private static MessageSearchParams params(int timeout) {
        return new MessageSearchParams().withServer("abcd1234").withTimeout(timeout);
    }

    private static Reply empty(final String delay) {
        return () -> withDelay(json("{\"items\":[]}"), delay);
    }

    private static Reply match(final String delay) {
        return () -> withDelay(json("{\"items\":[{\"id\":\"match-id\"}]}"), delay);
    }

    private static Reply pending(final String delay) {
        return () -> withDelay(new MockLowLevelHttpResponse().setStatusCode(202), delay);
    }

    private static Reply ready(final String delay) {
        return () -> withDelay(new MockLowLevelHttpResponse().setContentType("image/png").setContent(IMAGE), delay);
    }

    private static MockLowLevelHttpResponse json(String body) {
        return new MockLowLevelHttpResponse().setContentType("application/json; charset=UTF-8").setContent(body);
    }

    private static MockLowLevelHttpResponse withDelay(MockLowLevelHttpResponse response, String delay) {
        return delay == null ? response : response.addHeader("x-ms-delay", delay);
    }
}
