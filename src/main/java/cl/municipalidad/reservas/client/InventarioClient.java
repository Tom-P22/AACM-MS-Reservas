package cl.municipalidad.reservas.client;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ResponseStatusException;

@Component
public class InventarioClient {
    private final WebClient webClient;

    public InventarioClient(@Value("${INVENTARIO_BASE_URL:http://localhost:8087}") String baseUrl) {
        webClient = WebClient.builder().baseUrl(baseUrl)
                .codecs(configurer -> configurer.defaultCodecs().maxInMemorySize(512 * 1024)).build();
    }

    public List<Articulo> consultarCatalogo() {
        try {
            return webClient.get().uri("/api/v1/inventario/catalogo").retrieve()
                    .bodyToFlux(Articulo.class).collectList().block(Duration.ofSeconds(4));
        } catch (RuntimeException error) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "El inventario no está disponible.", error);
        }
    }

    public record Articulo(Long id, String nombre, Integer stockDisponible, BigDecimal precio) {}
}
