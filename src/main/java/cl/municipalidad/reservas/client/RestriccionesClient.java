package cl.municipalidad.reservas.client;

import java.time.Duration;
import java.time.LocalDate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ResponseStatusException;

@Component
public class RestriccionesClient {
    private final WebClient webClient;

    public RestriccionesClient(@Value("${RESTRICCIONES_BASE_URL:http://localhost:8090}") String baseUrl) {
        webClient = WebClient.builder().baseUrl(baseUrl).build();
    }

    public void validar(String token, Long usuario, LocalDate fecha) {
        Resultado resultado;
        try {
            resultado = webClient.post().uri("/api/v1/restricciones/validar")
                    .header("Authorization", token).bodyValue(new Consulta(usuario, fecha))
                    .retrieve().bodyToMono(Resultado.class).block(Duration.ofSeconds(4));
        } catch (RuntimeException error) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "No se pudo verificar si puedes reservar.", error);
        }
        if (resultado == null || resultado.aprobado() == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "No se pudo verificar si puedes reservar.");
        }
        if (!resultado.aprobado()) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, resultado.mensaje());
    }

    private record Consulta(Long idUsuario, LocalDate fechaReserva) {}
    private record Resultado(Boolean aprobado, String mensaje) {}
}
