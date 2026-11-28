package cl.municipalidad.reservas.service;

import cl.municipalidad.reservas.client.CanchasClient;
import cl.municipalidad.reservas.dto.request.DtoReservaRequest;
import cl.municipalidad.reservas.dto.response.DtoCanchaResponse;
import cl.municipalidad.reservas.model.ReservasModel;
import cl.municipalidad.reservas.repository.ReservasRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.web.server.ResponseStatusException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.stream.IntStream;
import java.util.List;

@Slf4j
@Service
public class ReservasService {

    private static final ZoneId HORARIO_MUNICIPAL = ZoneId.of("America/Santiago");

    private final ReservasRepository reservasRepository;
    private final CanchasClient canchasClient;

    public ReservasService(ReservasRepository reservasRepository, CanchasClient canchasClient) {
        this.reservasRepository = reservasRepository;
        this.canchasClient = canchasClient;
    }

    public List<LocalTime> consultarDisponibilidad(Integer idCancha, LocalDate fecha) {
        LocalDateTime ahora = LocalDateTime.now(ZoneOffset.UTC);
        List<ReservasModel> reservas = reservasRepository.findByIdCanchaAndFechaReserva(idCancha, fecha);
        return IntStream.rangeClosed(8, 21)
                .mapToObj(hora -> LocalTime.of(hora, 0))
                .filter(hora -> inicioUtc(fecha, hora).isAfter(ahora))
                .filter(hora -> !horarioOcupado(reservas, hora, hora.plusHours(1), ahora))
                .toList();
    }

    @Transactional(isolation = Isolation.SERIALIZABLE)
    public ReservasModel crearReserva(DtoReservaRequest request) {
        log.info("Iniciando proceso de creación de reserva para el usuario ID: {} en cancha ID: {}", 
                request.getIdUsuario(), request.getIdCancha());


        if (request.getHoraFin().isBefore(request.getHoraInicio()) || request.getHoraFin().equals(request.getHoraInicio())) {
            log.warn("Intento de reserva fallido: La hora de fin ({}) es anterior o igual a la de inicio ({})", 
                    request.getHoraFin(), request.getHoraInicio());
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, 
                    "La hora de fin debe ser estrictamente posterior a la hora de inicio.");
        }

        LocalDateTime ahora = LocalDateTime.now(ZoneOffset.UTC);
        if (!inicioUtc(request.getFechaReserva(), request.getHoraInicio()).isAfter(ahora)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El bloque debe comenzar en el futuro");
        }

        String token = null;
        try {
            ServletRequestAttributes attributes = (ServletRequestAttributes) RequestContextHolder.getRequestAttributes();
            if (attributes != null) {
                HttpServletRequest httpRequest = attributes.getRequest();
                token = httpRequest.getHeader("Authorization");
            }
        } catch (Exception e) {
            log.warn("No se pudo extraer el encabezado Authorization de la petición actual: {}", e.getMessage());
        }


        DtoCanchaResponse canchaDto = canchasClient.consultarCancha(token, request.getIdCancha());
        
        if (canchaDto == null || Boolean.FALSE.equals(canchaDto.getActivo())) {
            log.error("Reserva rechazada: La cancha con ID {} no existe en el sistema central.", request.getIdCancha());
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "La cancha especificada no existe.");
        }

        var reservasDelDia = reservasRepository.findByIdCanchaAndFechaReserva(request.getIdCancha(), request.getFechaReserva());
        if (horarioOcupado(reservasDelDia, request.getHoraInicio(), request.getHoraFin(), LocalDateTime.now(ZoneOffset.UTC))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "El horario ya no está disponible");
        }

        ReservasModel nuevaReserva = new ReservasModel();
        nuevaReserva.setIdCancha(request.getIdCancha());
        nuevaReserva.setIdUsuario(request.getIdUsuario());
        nuevaReserva.setFechaReserva(request.getFechaReserva());
        nuevaReserva.setHoraInicio(request.getHoraInicio());
        nuevaReserva.setHoraFin(request.getHoraFin());
        nuevaReserva.setEstadoReserva("PENDIENTE");
        nuevaReserva.setNombreCanchaForaneo(canchaDto.getNombre());
        nuevaReserva.setCupon(request.getCupon());

       
        nuevaReserva.setCreadoPor(obtenerInfoUsuarioLog());

        ReservasModel guardada = reservasRepository.save(nuevaReserva);
        log.info("Reserva creada con éxito. ID Asignado: {} Estado: {}", guardada.getIdReserva(), guardada.getEstadoReserva());
        
        return guardada;
    }

    @Transactional(isolation = Isolation.SERIALIZABLE)
    public List<ReservasModel> reservarCarrito(List<DtoReservaRequest> solicitudes) {
        var carrito = java.util.UUID.randomUUID().toString();
        return solicitudes.stream()
                .sorted(java.util.Comparator.comparing(DtoReservaRequest::getIdCancha)
                        .thenComparing(DtoReservaRequest::getFechaReserva)
                        .thenComparing(DtoReservaRequest::getHoraInicio))
                .map(solicitud -> {
                    var reserva = crearReserva(solicitud);
                    reserva.setCarrito(carrito);
                    return reserva;
                })
                .toList();
    }

    @Transactional
    public ReservasModel confirmarEstadoReserva(Long id, String nuevoEstado) {
        log.info("Cambiando estado de reserva ID: {} a -> {}", id, nuevoEstado);
        
        ReservasModel reserva = reservasRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Reserva no encontrada"));

        String estadoNormalizado = nuevoEstado.toUpperCase();
        if (!estadoNormalizado.equals("PENDIENTE") && !estadoNormalizado.equals("CONFIRMADA") && !estadoNormalizado.equals("CANCELADA")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Estado de reserva no válido");
        }

        reserva.setEstadoReserva(estadoNormalizado);
        return reservasRepository.save(reserva);
    }

    @Transactional
    public void confirmarPago(Long id, Long idUsuario) {
        confirmarPago(id, idUsuario, null, null);
    }

    @Transactional
    public void confirmarPago(Long id, Long idUsuario, String referenciaPago, Integer montoPorBloque) {
        ReservasModel reserva = reservasRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Reserva no encontrada"));
        if (idUsuario != null && !idUsuario.equals(reserva.getIdUsuario())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "La reserva pertenece a otro usuario");
        }
        if (reserva.getCarrito() != null && (referenciaPago == null || montoPorBloque == null || montoPorBloque <= 0)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El carrito se confirma con un pago de Webpay.");
        }
        var bloques = reserva.getCarrito() == null ? List.of(reserva) : reservasRepository.findByCarritoOrderByIdReserva(reserva.getCarrito());
        var ahora = LocalDateTime.now(ZoneOffset.UTC);
        for (var bloque : bloques) {
            if (referenciaPago != null && referenciaPago.equals(bloque.getReferenciaPago())) continue;
            if (!pendienteVigente(bloque, ahora)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Todos los bloques deben estar pendientes de pago.");
            }
            bloque.setEstadoReserva("CONFIRMADA");
            bloque.setReferenciaPago(referenciaPago);
            bloque.setMontoPagado(montoPorBloque);
            reservasRepository.save(bloque);
        }
    }

    public Integer contarReservasPorRango(LocalDate inicio, LocalDate fin) {
        Integer conteo = reservasRepository.countByFechaReservaBetween(inicio, fin);
        return conteo != null ? conteo : 0;
    }

    public String obtenerCanchaEstrella(LocalDate inicio, LocalDate fin) {
        List<String> resultados = reservasRepository.findCanchaEstrella(inicio, fin, PageRequest.of(0, 1));
        
        if (resultados != null && !resultados.isEmpty() && resultados.get(0) != null) {
            return resultados.get(0);
        }
        return "Sin datos";
    }

    private String obtenerInfoUsuarioLog() {
        try {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof Jwt jwt) {
                String nombre = jwt.getClaimAsString("name");
                String correo = jwt.getClaimAsString("email");
                
                nombre = (nombre != null) ? nombre : auth.getName();
                correo = (correo != null) ? correo : "sin-correo";
                
                return String.format("%s [%s]", nombre, correo);
            }
        } catch (Exception e) {
            log.warn("No se pudo extraer la info del usuario", e);
        }
        return "Usuario del Sistema"; 
    }

    @Transactional
    public void cancelarPropia(Long id, String idUsuario) {
        ReservasModel reserva = reservasRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Reserva no encontrada"));
        if (!reserva.getIdUsuario().toString().equals(idUsuario)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "La reserva pertenece a otro usuario");
        }
        if ("CANCELADA".equals(reserva.getEstadoReserva())) return;
        var ahora = LocalDateTime.now(ZoneOffset.UTC);
        boolean confirmadaFutura = "CONFIRMADA".equals(reserva.getEstadoReserva())
                && inicioUtc(reserva.getFechaReserva(), reserva.getHoraInicio()).isAfter(ahora);
        if (!confirmadaFutura && !pendienteVigente(reserva, ahora)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "El bloque ya no se puede cancelar.");
        }
        reserva.setEstadoReserva("CANCELADA");
    }

    private boolean horarioOcupado(List<ReservasModel> reservas, LocalTime inicio, LocalTime fin, LocalDateTime ahora) {
        return reservas.stream().anyMatch(reserva ->
                reserva.getHoraInicio().isBefore(fin) && reserva.getHoraFin().isAfter(inicio)
                && ("CONFIRMADA".equals(reserva.getEstadoReserva()) || pendienteVigente(reserva, ahora)));
    }

    private boolean pendienteVigente(ReservasModel reserva, LocalDateTime ahora) {
        return "PENDIENTE".equals(reserva.getEstadoReserva())
                && reserva.getFechaCreacion() != null
                && reserva.getFechaCreacion().plusMinutes(15).isAfter(ahora)
                && inicioUtc(reserva.getFechaReserva(), reserva.getHoraInicio()).isAfter(ahora);
    }

    private LocalDateTime inicioUtc(LocalDate fecha, LocalTime inicio) {
        return fecha.atTime(inicio).atZone(HORARIO_MUNICIPAL).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    public List<ReservasModel> obtenerReservasPorUsuario(Long idUsuario) {
        LocalDateTime ahora = LocalDateTime.now(ZoneOffset.UTC);
        return reservasRepository.findByIdUsuario(idUsuario).stream()
                .map(reserva -> "PENDIENTE".equals(reserva.getEstadoReserva()) && !pendienteVigente(reserva, ahora)
                        ? new ReservasModel(reserva.getIdReserva(), reserva.getIdCancha(), reserva.getIdUsuario(),
                                reserva.getFechaReserva(), reserva.getHoraInicio(), reserva.getHoraFin(),
                                "VENCIDA", reserva.getNombreCanchaForaneo(), reserva.getReferenciaPago(), reserva.getCupon(), reserva.getCarrito(), reserva.getMontoPagado(),
                                reserva.getFechaCreacion(), reserva.getCreadoPor())
                        : reserva)
                .toList();
    }
}
