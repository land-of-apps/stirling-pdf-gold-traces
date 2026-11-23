package stirling.software.proprietary.security.service;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.scheduling.annotation.EnableAsync;

import stirling.software.common.model.ApplicationProperties;
import stirling.software.proprietary.security.configuration.MailConfig;

/**
 * The mail sender as a Spring context builds it, sending to an SMTP server that accepts the
 * connection and then says nothing, which is the failure the timeouts exist for.
 */
class MailConfigSmtpTimeoutTest {

    private ServerSocket silentRelay;
    private ExecutorService relayThreads;
    private final List<Socket> accepted = new ArrayList<>();

    @BeforeEach
    void startTheSilentRelay() throws IOException {
        silentRelay = new ServerSocket(0);
        relayThreads = Executors.newCachedThreadPool();
        relayThreads.submit(
                () -> {
                    // Accept and hold: no SMTP greeting is ever written, so the client waits on
                    // its first read for as long as the socket stays open.
                    while (!silentRelay.isClosed()) {
                        accepted.add(silentRelay.accept());
                    }
                    return null;
                });
    }

    @AfterEach
    void stopTheSilentRelay() throws IOException {
        for (Socket socket : accepted) {
            socket.close();
        }
        silentRelay.close();
        relayThreads.shutdownNow();
    }

    private ApplicationContextRunner contextWith(String... properties) {
        List<String> all = new ArrayList<>();
        all.add("mail.enabled=true");
        all.add("mail.host=127.0.0.1");
        all.add("mail.port=" + silentRelay.getLocalPort());
        all.addAll(List.of(properties));
        return new ApplicationContextRunner()
                .withUserConfiguration(MailProps.class, MailConfig.class)
                .withPropertyValues(all.toArray(String[]::new));
    }

    @Test
    void theSmtpTimeoutsInTheEnvironmentReachTheSender() {
        contextWith(
                        "spring.mail.properties.mail.smtp.connectiontimeout=10000",
                        "spring.mail.properties.mail.smtp.timeout=30000",
                        "spring.mail.properties.mail.smtp.writetimeout=30000")
                .run(
                        context -> {
                            Properties props = javaMailPropertiesOf(context);
                            assertAll(
                                    "the three SMTP timeouts",
                                    () ->
                                            assertEquals(
                                                    "10000",
                                                    props.getProperty(
                                                            "mail.smtp.connectiontimeout")),
                                    () ->
                                            assertEquals(
                                                    "30000",
                                                    props.getProperty("mail.smtp.timeout")),
                                    () ->
                                            assertEquals(
                                                    "30000",
                                                    props.getProperty("mail.smtp.writetimeout")));
                        });
    }

    @Test
    void aRelayThatAcceptsAndThenGoesSilentDoesNotHoldTheSendingThread() {
        contextWith("spring.mail.properties.mail.smtp.timeout=2000")
                .run(
                        context -> {
                            JavaMailSenderImpl sender = context.getBean(JavaMailSenderImpl.class);
                            SimpleMailMessage message = new SimpleMailMessage();
                            message.setFrom("noreply@example.invalid");
                            message.setTo("someone@example.invalid");
                            message.setSubject("a message nobody will read");
                            message.setText("the relay never answers");

                            ExecutorService sending = Executors.newSingleThreadExecutor();
                            Throwable failure = null;
                            try {
                                Future<?> send = sending.submit(() -> sender.send(message));
                                send.get(20, TimeUnit.SECONDS);
                            } catch (TimeoutException stillWaiting) {
                                throw new AssertionError(
                                        "the send was still waiting on the silent relay after 20"
                                            + " seconds, so the thread is held for as long as the"
                                            + " relay stays up",
                                        stillWaiting);
                            } catch (ExecutionException failed) {
                                failure = failed.getCause();
                            } finally {
                                sending.shutdownNow();
                            }

                            assertInstanceOf(
                                    MailException.class,
                                    failure,
                                    "the send should give up on the silent relay, not succeed");
                        });
    }

    @Test
    void theApplicationsOwnSmtpSettingsStillWinOverTheEnvironment() {
        contextWith(
                        "spring.mail.properties.mail.smtp.auth=true",
                        "spring.mail.properties.mail.smtp.ssl.trust=smtp.example.invalid")
                .run(
                        context -> {
                            Properties props = javaMailPropertiesOf(context);
                            assertAll(
                                    "no credentials are configured, so authentication stays off",
                                    () ->
                                            assertEquals(
                                                    "false", props.getProperty("mail.smtp.auth")),
                                    () ->
                                            assertEquals(
                                                    "*", props.getProperty("mail.smtp.ssl.trust")));
                        });
    }

    @Test
    void aNotificationSendLeavesTheCallingThreadImmediately() {
        new ApplicationContextRunner()
                .withUserConfiguration(MailProps.class, MailConfig.class, AsyncMail.class)
                .withBean(EmailService.class)
                .withPropertyValues(
                        "mail.enabled=true",
                        "mail.host=127.0.0.1",
                        "mail.port=" + silentRelay.getLocalPort(),
                        "spring.mail.properties.mail.smtp.timeout=30000")
                .run(
                        context -> {
                            EmailService emails = context.getBean(EmailService.class);

                            long before = System.nanoTime();
                            emails.sendSimpleMail(
                                    "someone@example.invalid",
                                    "a notification nobody will read",
                                    "the relay never answers");
                            long millisSpentByTheCaller =
                                    (System.nanoTime() - before) / 1_000_000L;

                            assertTrue(
                                    millisSpentByTheCaller < 2_000,
                                    "the caller returned in "
                                            + millisSpentByTheCaller
                                            + "ms, so the send is off the calling thread");
                        });
    }

    private static Properties javaMailPropertiesOf(
            org.springframework.context.ApplicationContext context) {
        return context.getBean(JavaMailSenderImpl.class).getJavaMailProperties();
    }

    @Configuration(proxyBeanMethods = false)
    static class MailProps {

        @Bean
        ApplicationProperties applicationProperties(
                @Value("${mail.host}") String host, @Value("${mail.port}") int port) {
            ApplicationProperties properties = new ApplicationProperties();
            properties.getMail().setEnabled(true);
            properties.getMail().setHost(host);
            properties.getMail().setPort(port);
            properties.getMail().setStartTlsEnable(false);
            properties.getMail().setFrom("noreply@example.invalid");
            return properties;
        }
    }

    /**
     * Mirrors the application's own async setup: sends leave the caller on a virtual thread, so a
     * relay that never answers parks that thread rather than the request thread.
     */
    @Configuration(proxyBeanMethods = false)
    @EnableAsync
    static class AsyncMail {}
}
