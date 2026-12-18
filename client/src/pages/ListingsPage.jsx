import { useMemo, useState } from 'react'
import { MapContainer, Marker, Popup, TileLayer, useMapEvents } from 'react-leaflet'
import L from 'leaflet'
import 'leaflet/dist/leaflet.css'
import '../leaflet.css'
import { addActivity } from '../utils/activity'

const DEFAULT_LOCATION = [28.6139, 77.2090]

const LOCATION_ICON = L.divIcon({
    className: 'listing-location-marker',
    html: '<span></span>',
    iconSize: [24, 24],
    iconAnchor: [12, 24],
})

function LocationPicker({ location, setLocation }) {
    useMapEvents({
        click(event) {
            setLocation([event.latlng.lat, event.latlng.lng])
        },
    })

    return location ? <Marker position={location} icon={LOCATION_ICON}><Popup>Selected location</Popup></Marker> : null
}

function ListingsPage({ member }) {
    const [activeType, setActiveType] = useState('clothes')
    const [location, setLocation] = useState(DEFAULT_LOCATION)
    const [imagePreview, setImagePreview] = useState('')
    const [message, setMessage] = useState('')
    const [listings, setListings] = useState(() => {
        try {
            return JSON.parse(localStorage.getItem('blanket-run-listings') || '[]')
        } catch {
            return []
        }
    })

    const mapCenter = useMemo(() => location || DEFAULT_LOCATION, [location])

    const readImage = (event) => {
        const file = event.target.files?.[0]
        if (!file) return

        if (file.size > 2 * 1024 * 1024) {
            setMessage('Please choose an image smaller than 2 MB.')
            return
        }

        const reader = new FileReader()
        reader.onload = () => setImagePreview(String(reader.result))
        reader.readAsDataURL(file)
    }

    const useMyLocation = () => {
        if (!navigator.geolocation) {
            setMessage('Location services are not supported by this browser.')
            return
        }

        navigator.geolocation.getCurrentPosition(
            ({ coords }) => {
                setLocation([coords.latitude, coords.longitude])
                setMessage('Your current location was selected.')
            },
            () => setMessage('Could not access your location. Click the map instead.'),
        )
    }

    const submitListing = (event) => {
        event.preventDefault()
        const form = new FormData(event.currentTarget)

        const listing = {
            id: crypto.randomUUID?.() || String(Date.now()),
            type: activeType,
            title: form.get('title'),
            quantity: activeType === 'clothes' ? Number(form.get('quantity')) : Number(form.get('needed')),
            itemType: form.get('itemType') || 'General need',
            address: form.get('address'),
            contact: form.get('contact'),
            details: form.get('details'),
            latitude: location[0],
            longitude: location[1],
            image: imagePreview,
            createdBy: member?.name || 'Active member',
            createdAt: new Date().toISOString(),
        }

        const next = [listing, ...listings]
        setListings(next)
        localStorage.setItem('blanket-run-listings', JSON.stringify(next))
        setMessage(`${activeType === 'clothes' ? 'Blanket listing' : 'Shelter listing'} published.`)
        setImagePreview('')
        event.currentTarget.reset()

        addActivity({
            person: member?.name || 'Active member',
            icon: activeType === 'clothes' ? 'C' : 'S',
            message: `Published ${activeType === 'clothes' ? 'a clothes listing' : 'a shelter request'}: ${listing.title} (${listing.quantity} items)`,
        })
    }

    return (
        <section className="dashboard-content listing-page">
            <div className="page-heading">
                <div><p>ACTIVE MEMBER</p><h1>Community listings</h1></div>
                <p>Add available clothes or shelter needs</p>
            </div>

            {message && <div className="alert listing-alert">{message}</div>}

            <div className="listing-layout">
                <div>
                    <div className="listing-tabs">
                        <button className={activeType === 'clothes' ? 'active' : ''} onClick={() => { setActiveType('clothes'); setMessage('') }}>Clothes listing</button>
                        <button className={activeType === 'shelter' ? 'active' : ''} onClick={() => { setActiveType('shelter'); setMessage('') }}>Shelter listing</button>
                    </div>

                    <form className="listing-form" onSubmit={submitListing}>
                        {activeType === 'clothes' ? (
                            <>
                                <label>Listing title<input name="title" placeholder="Warm blankets bundle" required /></label>
                                <div className="form-grid">
                                    <label>Item type<select name="itemType"><option>BLANKET</option><option>JACKET_ADULT</option><option>SWEATER_KID</option><option>SHAWL</option></select></label>
                                    <label>Quantity<input name="quantity" type="number" min="1" defaultValue="1" required /></label>
                                </div>
                            </>
                        ) : (
                            <>
                                <label>Shelter name<input name="title" placeholder="Central Community Shelter" required /></label>
                                <div className="form-grid">
                                    <label>Needed item<select name="itemType"><option>BLANKET</option><option>JACKET_ADULT</option><option>SWEATER_KID</option><option>SHAWL</option></select></label>
                                    <label>Quantity needed<input name="needed" type="number" min="1" defaultValue="10" required /></label>
                                </div>
                            </>
                        )}

                        <label>Address<input name="address" placeholder="Street address or pickup location" required /></label>
                        <label>{activeType === 'clothes' ? 'Pickup contact' : 'Shelter contact'}<input name="contact" placeholder="Phone or email" /></label>
                        <label>Details<textarea name="details" maxLength="300" placeholder="Condition, collection instructions, opening hours…" /></label>

                        <label className="image-upload">
                            <span>Listing image</span>
                            <input type="file" accept="image/*" onChange={readImage} />
                            {imagePreview ? <img src={imagePreview} alt="Listing preview" /> : <span className="upload-placeholder">Choose a photo</span>}
                        </label>

                        <button className="button-dark publish-button" type="submit">Publish listing</button>
                    </form>
                </div>

                <aside className="listing-map-column">
                    <div className="map-header"><div><p>LOCATION</p><strong>Pin the exact area</strong></div><button type="button" onClick={useMyLocation}>Use my location</button></div>
                    <MapContainer center={mapCenter} zoom={13} scrollWheelZoom className="listing-map">
                        <TileLayer attribution='&copy; OpenStreetMap contributors' url="https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png" />
                        <LocationPicker location={location} setLocation={setLocation} />
                    </MapContainer>
                    <p className="coordinates">{location[0].toFixed(5)}, {location[1].toFixed(5)}</p>
                </aside>
            </div>

            <div className="published-section">
                <h2>Published listings</h2>
                <div className="listing-grid">
                    {listings.map((listing) => (
                        <article className="listing-card" key={listing.id}>
                            {listing.image ? <img src={listing.image} alt={listing.title} /> : <div className="listing-image-placeholder">NO IMAGE</div>}
                            <div className="listing-card-body">
                                <div className="listing-card-meta"><span>{listing.type === 'clothes' ? 'CLOTHES' : 'SHELTER'}</span><span>{listing.quantity} × {listing.itemType.replaceAll('_', ' ')}</span></div>
                                <h3>{listing.title}</h3>
                                <p>{listing.address}</p>
                                <small>Listed by {listing.createdBy} · {listing.latitude.toFixed(3)}, {listing.longitude.toFixed(3)}</small>
                            </div>
                        </article>
                    ))}
                </div>
                {!listings.length && <div className="empty">No listings published yet.</div>}
            </div>
        </section>
    )
}

export default ListingsPage
