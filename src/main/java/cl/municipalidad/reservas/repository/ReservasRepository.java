package cl.municipalidad.reservas.repository;

import cl.municipalidad.reservas.model.ReservasModel;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import jakarta.persistence.LockModeType;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

@Repository
public interface ReservasRepository extends JpaRepository<ReservasModel, Long> {

    List<ReservasModel> findByIdUsuario(Long idUsuario);

    org.springframework.data.domain.Slice<ReservasModel> findAllByOrderByIdReservaDesc(Pageable pagina);

    List<ReservasModel> findByIdCanchaAndFechaReserva(Integer idCancha, LocalDate fechaReserva);

    @Query("SELECT DISTINCT r FROM ReservasModel r JOIN r.implementos i "
            + "WHERE i.idImplemento = :id AND i.fecha = :fecha AND i.hora = :hora")
    List<ReservasModel> findByImplementoYBloque(@Param("id") Long id, @Param("fecha") LocalDate fecha,
                                              @Param("hora") java.time.LocalTime hora);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM ReservasModel r WHERE r.idReserva = :id")
    Optional<ReservasModel> findByIdForUpdate(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<ReservasModel> findByCarritoOrderByIdReserva(String carrito);
    
    long countByEstadoReserva(String estadoReserva);

    Integer countByFechaReservaBetween(LocalDate fechaInicio, LocalDate fechaFin);

   
    @Query("SELECT r.nombreCanchaForaneo FROM ReservasModel r " +
           "WHERE r.fechaReserva BETWEEN :inicio AND :fin " +
           "GROUP BY r.nombreCanchaForaneo " +
           "ORDER BY COUNT(r) DESC")
    List<String> findCanchaEstrella(@Param("inicio") LocalDate inicio, @Param("fin") LocalDate fin, Pageable pageable);
}
