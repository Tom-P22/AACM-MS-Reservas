package cl.municipalidad.reservas.controller;

import cl.municipalidad.reservas.dto.request.DtoReservaRequest;
import cl.municipalidad.reservas.dto.request.DtoImplementoRequest;
import cl.municipalidad.reservas.model.ReservasModel;
import cl.municipalidad.reservas.service.ReservasService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import org.springframework.web.server.ResponseStatusException;
import java.time.LocalDate;
import java.time.LocalTime;

@RestController
@RequestMapping("/api/v1/reservas")
@Tag(name = "Módulo de Reservas", description = "Endpoints para la creación, consulta y analítica operacional de reservas de canchas.")
public class ReservasController {

    private final ReservasService reservasService;

    public record Carrito(@jakarta.validation.constraints.NotEmpty @jakarta.validation.constraints.Size(max = 20)
                          List<@jakarta.validation.constraints.NotNull @Valid DtoReservaRequest> reservas,
                          @jakarta.validation.constraints.Size(max = 20)
                          List<@jakarta.validation.constraints.NotNull @Valid DtoImplementoRequest> implementos) {}

    @Value("${PAGOS_RESERVAS_SECRET:}")
    private String pagosSecret;

    public ReservasController(ReservasService reservasService) {
        this.reservasService = reservasService;
    }


    @GetMapping("/{id}/cancha-para-resena")
    public Integer canchaParaResena(@PathVariable Long id, org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken auth) {
        Object usuario = auth.getToken().getClaims().get("userId");
        if (!(usuario instanceof Number numero)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        return reservasService.canchaParaResena(id, numero.longValue());
    }

    @GetMapping("/disponibilidad")
    public List<LocalTime> consultarDisponibilidad(@RequestParam Integer idCancha, @RequestParam LocalDate fecha) {
        return reservasService.consultarDisponibilidad(idCancha, fecha);
    }

    @PostMapping("/carrito")
    @PreAuthorize("hasAnyRole('ADMIN', 'USER')")
    @ResponseStatus(HttpStatus.CREATED)
    public List<ReservasModel> reservarCarrito(@Valid @RequestBody Carrito carrito, JwtAuthenticationToken autenticacion) {
        Number usuario = autenticacion.getToken().getClaim("userId");
        if (usuario == null || carrito.reservas().stream().anyMatch(r -> !r.getIdUsuario().equals(usuario.longValue()))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Solo puedes reservar para tu cuenta.");
        }
        if (carrito.reservas().stream().map(r -> r.getCupon()).distinct().count() != 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Usa el mismo cupón para los bloques del carrito.");
        }
        try {
            return reservasService.reservarCarrito(carrito.reservas(), carrito.implementos() == null ? List.of() : carrito.implementos());
        } catch (PessimisticLockingFailureException conflicto) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Actualiza la disponibilidad y vuelve a intentar.", conflicto);
        }
    }

    @PutMapping("/{id}/cancelar")
    @PreAuthorize("hasAnyRole('ADMIN', 'USER')")
    public ResponseEntity<Void> cancelarPropia(@PathVariable Long id, JwtAuthenticationToken autenticacion) {
        reservasService.cancelarPropia(id, autenticacion.getToken().getClaimAsString("userId"));
        return ResponseEntity.noContent().build();
    }

    public record PaginaReservas(List<ReservaOperativa> reservas, boolean haySiguiente) {}

    public record ReservaOperativa(Long idReserva, Long idUsuario, String nombreCanchaForaneo, LocalDate fechaReserva,
                                    LocalTime horaInicio, LocalTime horaFin, String estadoReserva, Integer montoPagado,
                                    List<cl.municipalidad.reservas.model.ImplementoReservado> implementos) {
        static ReservaOperativa of(ReservasModel reserva) {
            return new ReservaOperativa(reserva.getIdReserva(), reserva.getIdUsuario(), reserva.getNombreCanchaForaneo(),
                    reserva.getFechaReserva(), reserva.getHoraInicio(), reserva.getHoraFin(), reserva.getEstadoReserva(),
                    reserva.getMontoPagado(), reserva.getImplementos());
        }
    }

    @GetMapping("/administracion")
    @PreAuthorize("hasAnyRole('ADMIN', 'ENCARGADO')")
    @Operation(summary = "Consultar reservas municipales por página")
    public PaginaReservas listarAdministracion(@RequestParam(defaultValue = "0") int pagina) {
        if (pagina < 0 || pagina > 100000) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Página inválida.");
        var resultado = reservasService.obtenerReservasMunicipales(pagina);
        return new PaginaReservas(resultado.getContent().stream().map(ReservaOperativa::of).toList(), resultado.hasNext());
    }

    @GetMapping("/administracion/confirmadas")
    @PreAuthorize("hasRole('ADMIN')")
    public long reservasConfirmadas() {
        return reservasService.contarConfirmadas();
    }

    @PutMapping("/administracion/{id}/cancelar")
    @PreAuthorize("hasRole('ADMIN')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancelarAdministrativamente(@PathVariable Long id) {
        reservasService.cancelarAdministrativamente(id);
    }

    @GetMapping("/usuario/{idUsuario}")
    @PreAuthorize("hasRole('ADMIN') or (hasRole('USER') and principal.claims['userId'] == #p0)")
    @Operation(summary = "Obtener reservas por ID de usuario", description = "Recupera un listado histórico de todas las reservas asociadas a un ciudadano específico.")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Listado recuperado exitosamente",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ReservasModel.class))),
        @ApiResponse(responseCode = "401", description = "No autorizado - Token inválido o no provisto", content = @Content),
        @ApiResponse(responseCode = "403", description = "Prohibido - No tienes permisos para ver este recurso", content = @Content)
    })
    public ResponseEntity<List<ReservasModel>> obtenerReservasPorUsuario(@PathVariable("idUsuario") Long idUsuario) {
    List<ReservasModel> reservas = reservasService.obtenerReservasPorUsuario(idUsuario);
    return ResponseEntity.ok(reservas);
}

    @PostMapping
    @PreAuthorize("hasRole('ADMIN') or (hasRole('USER') and principal.claims['userId'] == #p0.idUsuario)")
    @Operation(summary = "Generar una nueva reserva", description = "Registra una reserva validando internamente la existencia de la cancha mediante comunicación asíncrona/síncrona con ms-canchas.")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "201", description = "Reserva creada con éxito",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ReservasModel.class))),
        @ApiResponse(responseCode = "400", description = "Datos de entrada inválidos o error en validaciones de negocio (fechas pasadas, etc.)", content = @Content),
        @ApiResponse(responseCode = "401", description = "No autorizado", content = @Content)
    })
    public ResponseEntity<ReservasModel> generarNuevaReserva(@Valid @RequestBody DtoReservaRequest request) {
        try {
            ReservasModel reservaGuardada = reservasService.crearReserva(request);
            return ResponseEntity.status(HttpStatus.CREATED).body(reservaGuardada);
        } catch (PessimisticLockingFailureException conflicto) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "El horario está siendo reservado. Actualiza la disponibilidad.", conflicto);
        }
    }


    @PutMapping("/{id}/estado")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Actualizar estado de una reserva", description = "Permite a los administradores modificar el estado operacional de una reserva (CONFIRMADA, CANCELADA, PENDIENTE).")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Estado de reserva actualizado correctamente",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ReservasModel.class))),
        @ApiResponse(responseCode = "400", description = "Transición de estado no válida", content = @Content),
        @ApiResponse(responseCode = "401", description = "No autorizado", content = @Content),
        @ApiResponse(responseCode = "404", description = "ID de reserva no encontrado", content = @Content)
    })
    public ResponseEntity<ReservasModel> actualizarEstado(
            @Parameter(description = "ID de la reserva a modificar", example = "1", required = true)
            @PathVariable("id") Long id,
            @Parameter(description = "Nuevo estado aplicable", example = "CONFIRMADA", required = true)
            @RequestParam("nuevoEstado") String nuevoEstado) {

        ReservasModel reservaActualizada = reservasService.confirmarEstadoReserva(id, nuevoEstado);
        return ResponseEntity.ok(reservaActualizada);
    }

    @io.swagger.v3.oas.annotations.Hidden
    @PutMapping("/internal/{id}/confirmar-pago")
    public ResponseEntity<Void> confirmarPago(
            @PathVariable("id") Long id,
            @RequestHeader(name = "X-Pagos-Reservas-Secret", defaultValue = "") String secret,
            @RequestHeader(name = "X-Referencia-Pago", required = false) String referenciaPago,
            @RequestHeader(name = "X-Monto-Por-Bloque", required = false) Integer montoPorBloque,
            @RequestHeader(name = "X-Descuento-Porcentaje", required = false) Integer descuento,
            JwtAuthenticationToken authentication) {
        if (pagosSecret.isBlank() || !MessageDigest.isEqual(
                pagosSecret.getBytes(StandardCharsets.UTF_8), secret.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Confirmación interna no autorizada");
        }
        Number userId = authentication.getToken().getClaim("userId");
        boolean admin = authentication.getAuthorities().stream()
                .anyMatch(authority -> authority.getAuthority().equals("ROLE_ADMIN"));
        if (!admin && userId == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Vuelve a iniciar sesión");
        }
        if (referenciaPago != null && !referenciaPago.matches("A[0-9a-f]{25}")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Referencia de pago inválida");
        }
        if (descuento != null && (descuento < 0 || descuento > 100)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Descuento inválido");
        }
        reservasService.confirmarPago(id, admin ? null : userId.longValue(), referenciaPago, montoPorBloque, descuento);
        return ResponseEntity.noContent().build();
    }

 
    @GetMapping("/analitica/conteo")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Contar total de reservas por rango de fechas", description = "Endpoint administrativo para obtener métricas cuantitativas globales dentro de un rango determinado.")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Métrica calculada con éxito",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = Integer.class))),
        @ApiResponse(responseCode = "401", description = "No autorizado", content = @Content)
    })
    public ResponseEntity<Integer> obtenerTotalReservas(
            @Parameter(description = "Fecha de inicio del reporte (AAAA-MM-DD)", example = "2026-01-01", required = true)
            @RequestParam("fechaInicio") LocalDate fechaInicio,
            @Parameter(description = "Fecha de fin del reporte (AAAA-MM-DD)", example = "2026-12-31", required = true)
            @RequestParam("fechaFin") LocalDate fechaFin) {
        
        Integer total = reservasService.contarReservasPorRango(fechaInicio, fechaFin);
        return ResponseEntity.ok(total);
    }

    //Buscar cancha mas solicitada
    @GetMapping("/analitica/cancha-estrella")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Obtener nombre de la cancha más solicitada", description = "Analiza las reservas del rango indicado y retorna el nombre de la cancha con mayor demanda.")
    @ApiResponses(value = {
        @ApiResponse(responseCode = "200", description = "Nombre de cancha resuelto",
            content = @Content(mediaType = "text/plain", schema = @Schema(implementation = String.class, example = "Estadio Municipal N°1"))),
        @ApiResponse(responseCode = "401", description = "No autorizado", content = @Content)
    })
    public ResponseEntity<String> obtenerCanchaEstrella(
            @Parameter(description = "Fecha inicial de análisis", example = "2026-06-01", required = true)
            @RequestParam("fechaInicio") LocalDate fechaInicio,
            @Parameter(description = "Fecha final de análisis", example = "2026-06-30", required = true)
            @RequestParam("fechaFin") LocalDate fechaFin) {

        String cancha = reservasService.obtenerCanchaEstrella(fechaInicio, fechaFin);
        return ResponseEntity.ok(cancha);
    }
}
