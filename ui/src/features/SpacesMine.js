import React from 'react'
import PropTypes from 'prop-types'
import { format, isSameDay, parseISO } from 'date-fns'

// The next space reservations of the user, below the month of the
// SpacesCalendar: each goes to its day, and has a link to its order.

const MAX_SHOWN = 5

const periodOf = ({ startDate, endDate, startTime, endTime }, locale) => {
  const [start, end] = [startDate, endDate].map(d => parseISO(d))
  const day = d => format(d, 'EEE d MMM', { locale })
  if (isSameDay(start, end)) return [day(start), startTime && `${startTime}–${endTime}`].filter(Boolean).join(' · ')
  return `${[day(start), startTime].filter(Boolean).join(' ')} – ${[day(end), endTime].filter(Boolean).join(' ')}`
}

const SpacesMine = ({ reservations, locale, onShow, allHref, txt }) => (
  <section className="spaces-mine" aria-labelledby="spaces-mine-title">
    <h2 id="spaces-mine-title" className="spaces-mine__title">
      {txt.mine}
    </h2>
    {!reservations ? (
      <p className="spaces-mine__empty">{txt.mineLoading}</p>
    ) : reservations.length === 0 ? (
      <p className="spaces-mine__empty">{txt.mineNone}</p>
    ) : (
      <>
        <ul className="spaces-mine__list">
          {reservations.slice(0, MAX_SHOWN).map(r => {
            const period = periodOf(r, locale)
            return (
              <li key={r.id} className="spaces-mine__item">
                <button type="button" className="spaces-mine__show" onClick={() => onShow(r)} title={txt.mineShow}>
                  <span className="spaces-mine__period">{period}</span>
                  <span>{r.name}</span>
                  {r.pending && <span className="spaces-mine__pending">{txt.pending}</span>}
                </button>
                {r.href && (
                  <a href={r.href} className="spaces-mine__order" aria-label={`${txt.mineOrder}: ${r.name}, ${period}`}>
                    {txt.mineOrder}
                  </a>
                )}
              </li>
            )
          })}
        </ul>
        {allHref && (
          <a href={allHref} className="spaces-mine__all">
            {txt.mineAll}
          </a>
        )}
      </>
    )}
  </section>
)

SpacesMine.propTypes = {
  /** in order, null while loading (see SpacesCalendar) */
  reservations: PropTypes.array,
  /** date-fns locale */
  locale: PropTypes.object,
  /** called with the reservation whose day is to be shown */
  onShow: PropTypes.func.isRequired,
  /** the page with all orders */
  allHref: PropTypes.string,
  txt: PropTypes.shape({
    mine: PropTypes.string,
    mineLoading: PropTypes.string,
    mineNone: PropTypes.string,
    mineShow: PropTypes.string,
    mineOrder: PropTypes.string,
    mineAll: PropTypes.string,
    pending: PropTypes.string
  }).isRequired
}

export default SpacesMine
