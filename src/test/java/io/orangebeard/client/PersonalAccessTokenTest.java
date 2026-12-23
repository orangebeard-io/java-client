package io.orangebeard.client;

import io.orangebeard.client.support.FakeOrangebeard;
import io.orangebeard.client.v3.OrangebeardAsyncV3Client;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import io.orangebeard.client.support.HideOrangebeardVariables;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junitpioneer.jupiter.ClearEnvironmentVariable;
import org.junitpioneer.jupiter.ClearSystemProperty;
import org.junitpioneer.jupiter.SetSystemProperty;

import static org.assertj.core.api.Assertions.assertThat;

@ClearEnvironmentVariable(key = "orangebeard.token")
@ClearSystemProperty(key = "orangebeard.token")
@HideOrangebeardVariables
class PersonalAccessTokenTest {
    private static final String PAT = "obp_personalToken_123-abc";
    private static final UUID LISTENER_TOKEN = UUID.fromString("722f2956-4ef9-455f-a8aa-2be5408ec6d0");

    private FakeOrangebeard server;

    @BeforeEach
    void setUp() {
        server = new FakeOrangebeard();
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    @Test
    @SetSystemProperty(key = "orangebeard.token", value = " " + PAT + " ")
    void a_personal_access_token_is_read_from_the_configuration() {
        OrangebeardProperties properties = new OrangebeardProperties("no.properties", "no.json");

        assertThat(properties.getToken()).isEqualTo(PAT);
        assertThat(properties.getAccessToken()).isNull();
    }

    @Test
    @SetSystemProperty(key = "orangebeard.accessToken", value = PAT)
    void a_personal_access_token_is_read_from_the_access_token_property() {
        assertThat(new OrangebeardProperties("no.properties", "no.json").getToken()).isEqualTo(PAT);
    }

    @Test
    void a_listener_token_is_still_available_as_uuid() {
        var properties = new OrangebeardProperties(server.url(), LISTENER_TOKEN, FakeOrangebeard.PROJECT, "set");

        assertThat(properties.getToken()).isEqualTo(LISTENER_TOKEN.toString());
        assertThat(properties.getAccessToken()).isEqualTo(LISTENER_TOKEN);
    }

    @Test
    void the_token_is_not_part_of_the_string_representation() {
        var properties = new OrangebeardProperties(server.url(), PAT, FakeOrangebeard.PROJECT, "set");

        assertThat(properties.toString()).doesNotContain(PAT);
    }

    @Test
    void a_missing_uuid_token_means_the_configuration_is_incomplete() {
        var properties = new OrangebeardProperties(server.url(), (UUID) null, FakeOrangebeard.PROJECT, "set");

        assertThat(properties.requiredValuesArePresent()).isFalse();
    }

    @Test
    void the_client_sends_a_personal_access_token_as_bearer_token() {
        var client = new OrangebeardAsyncV3Client(new OrangebeardProperties(server.url(), PAT, FakeOrangebeard.PROJECT, "set"));

        client.startTestRunAndAwaitRealUUID(new io.orangebeard.client.entity.StartV3TestRun("set", "d", java.util.Set.of()));

        assertThat(server.requests().get(0).authorization()).isEqualTo("Bearer " + PAT);
    }

    @Test
    void the_command_line_accepts_a_personal_access_token() {
        var out = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);

        int exit = Cli.run(new String[]{"-x", "start", "-t", PAT},
                new OrangebeardProperties(server.url(), LISTENER_TOKEN, FakeOrangebeard.PROJECT, "set"), out, out);

        assertThat(exit).isZero();
        assertThat(server.requests().get(0).authorization()).isEqualTo("Bearer " + PAT);
    }
}
