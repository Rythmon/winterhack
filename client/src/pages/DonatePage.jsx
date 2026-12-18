import { useEffect, useState } from 'react'
import { api } from '../api'

function DonatePage({ member }) {
    const [points, setPoints] = useState([])
    const [selected, setSelected] = useState('')
    const [message, setMessage] = useState('')
    const [error, setError] = useState('')

    useEffect(() => {
        api.getCollectionPoints().then((data) => { setPoints(data); setSelected(data[0]?.cpId || '') }).catch((err) => setError(err.message))
    }, [])

    const submit = async (event) => {
        event.preventDefault()
        if (!selected) return setError('Choose a collection point')
        const form = new FormData(event.currentTarget)
        try {
            await api.addDonation(selected, { itemType: form.get('itemType'), qty: Number(form.get('qty')), note: form.get('note') || '' })
            setMessage('Your clothes have been listed for collection.')
            addActivity({
                person: member?.name || 'Active member',
                icon: 'D',
                message: `Listed ${form.get('qty')} ${String(form.get('itemType')).replaceAll('_', ' ').toLowerCase()} items for collection`,
            })
            event.currentTarget.reset()
        } catch (err) { setError(err.message) }
    }

    return <section className="dashboard-content"><div className="page-heading"><div><p>DONOR</p><h1>List clothes</h1></div></div>{error && <div className="alert">{error}</div>}{message && <div className="alert">{message}</div>}<form className="form-card" onSubmit={submit}><label>Collection point<select value={selected} onChange={(event) => setSelected(event.target.value)}>{points.map((point) => <option value={point.cpId} key={point.cpId}>{point.name}</option>)}</select></label><label>Item type<select name="itemType"><option>BLANKET</option><option>JACKET_ADULT</option><option>SWEATER_KID</option><option>SHAWL</option></select></label><label>Quantity<input name="qty" type="number" min="1" defaultValue="1" required /></label><label>Pickup note<textarea name="note" maxLength="200" placeholder="Pickup details, condition, or bundle size" /></label><button className="button-dark" type="submit">List for collection</button></form></section>
}

export default DonatePage
