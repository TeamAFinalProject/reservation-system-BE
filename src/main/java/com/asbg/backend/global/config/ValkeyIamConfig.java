package com.asbg.backend.global.config;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;

import io.lettuce.core.RedisCredentials;
import io.lettuce.core.RedisCredentialsProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.data.redis.autoconfigure.LettuceClientConfigurationBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConfiguration;
import org.springframework.data.redis.connection.lettuce.RedisCredentialsProviderFactory;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.signer.Aws4Signer;
import software.amazon.awssdk.auth.signer.params.Aws4PresignerParams;
import software.amazon.awssdk.http.SdkHttpFullRequest;
import software.amazon.awssdk.http.SdkHttpMethod;
import software.amazon.awssdk.regions.Region;

/**
 * IAM 인증을 켠 환경에서 Lettuce 연결에 ElastiCache 인증 토큰을 공급한다.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.valkey.iam.enabled", havingValue = "true")
public class ValkeyIamConfig {

    @Bean(destroyMethod = "close")
    DefaultCredentialsProvider valkeyAwsCredentialsProvider() {
        // ECS에서는 기본 자격 증명 체인이 태스크 역할의 임시 자격 증명을 가져온다.
        return DefaultCredentialsProvider.builder().build();
    }

    @Bean
    LettuceClientConfigurationBuilderCustomizer valkeyIamAuthentication(
            DefaultCredentialsProvider valkeyAwsCredentialsProvider,
            @Value("${app.valkey.iam.username}") String username,
            @Value("${app.valkey.iam.replication-group-id}") String replicationGroupId,
            @Value("${app.valkey.iam.region}") String region,
            @Value("${spring.data.redis.ssl.enabled:false}") boolean tlsEnabled) {

        if (!tlsEnabled) {
            throw new IllegalStateException("Valkey IAM authentication requires TLS");
        }

        Aws4Signer signer = Aws4Signer.create();
        Region signingRegion = Region.of(region);

        // 토큰 서명에는 복제 그룹 ID를 사용한다. 실제 접속 주소와 TLS는 Redis 설정에서 가져온다.
        SdkHttpFullRequest request = SdkHttpFullRequest.builder()
                .method(SdkHttpMethod.GET)
                .uri(URI.create("http://" + replicationGroupId + "/"))
                .putRawQueryParameter("Action", "connect")
                .putRawQueryParameter("User", username)
                .build();

        // Lettuce가 연결 자격 증명을 요청할 때마다 15분 동안 유효한 토큰을 발급한다.
        // AWS 자격 증명 조회는 별도 스레드에서 수행해 Lettuce의 네트워크 스레드를 막지 않는다.
        RedisCredentialsProvider credentialsProvider = () -> Mono.fromCallable(() -> {
            Aws4PresignerParams params = Aws4PresignerParams.builder()
                    .awsCredentials(valkeyAwsCredentialsProvider.resolveCredentials())
                    .signingName("elasticache")
                    .signingRegion(signingRegion)
                    .expirationTime(Instant.now().plus(Duration.ofMinutes(15)))
                    .build();

            String signedUrl = signer.presign(request, params).getUri().toASCIIString();
            // ElastiCache는 서명된 URL에서 스킴을 뺀 문자열을 비밀번호 자리에 받는다.
            String token = signedUrl.substring("http://".length());
            return RedisCredentials.just(username, token);
        }).subscribeOn(Schedulers.boundedElastic());

        return builder -> builder.redisCredentialsProviderFactory(
                new RedisCredentialsProviderFactory() {
                    @Override
                    public RedisCredentialsProvider createCredentialsProvider(
                            RedisConfiguration redisConfiguration) {
                        return credentialsProvider;
                    }
                }
        );
    }
}
