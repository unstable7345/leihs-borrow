require "spec_helper"
require_relative "graphql_helper"

describe "spaces" do
  let(:pool) do
    FactoryBot.create(:inventory_pool,
      hourly_reservations: true,
      hourly_reservations_start_time: "09:00",
      hourly_reservations_end_time: "13:00")
  end
  let(:user) { FactoryBot.create(:user) }
  let(:other_user) { FactoryBot.create(:user) }
  let(:date) { Date.today + 7.days }

  def space_model(name)
    FactoryBot.create(:leihs_model,
      product: name,
      items: [FactoryBot.create(:item, responsible: pool, is_borrowable: true)])
  end

  let!(:buc_10) { space_model("Buc 10") }
  let!(:buc_2) { space_model("Buc 2") }
  let!(:sala) { space_model("Sala de Control") }
  let!(:camera) { space_model("Camera") }

  before do
    FactoryBot.create(:direct_access_right, inventory_pool: pool, user: user)
    FactoryBot.create(:direct_access_right, inventory_pool: pool, user: other_user)

    spaces = FactoryBot.create(:category, name: "Espacios",
      children: [
        FactoryBot.create(:category, name: "Bucs", direct_models: [buc_10, buc_2]),
        FactoryBot.create(:category, name: "Salas", direct_models: [sala])
      ])
    spaces.update(outlook_calendar: "so@example.com")
    FactoryBot.create(:category, name: "Cameras", direct_models: [camera])

    # Buc 2 reserved by someone else from 10:00 to 11:00
    FactoryBot.create(:reservation,
      user: other_user,
      inventory_pool: pool,
      leihs_model: buc_2,
      status: "approved",
      start_date: date.to_s,
      end_date: date.to_s,
      start_time: "10:00",
      end_time: "11:00")
  end

  let(:spaces_query) do
    <<~GRAPHQL
      query($date: Date!) {
        spaces {
          name
          categoryName
          model { id }
          inventoryPool { id }
          day(date: $date) {
            closed
            closedInfo
            steps { startTime endTime quantity }
          }
        }
      }
    GRAPHQL
  end

  def free_steps(space)
    space[:day][:steps].map { |s| [s[:startTime], s[:quantity]] }
  end

  it "lists the spaces by category and name with the free steps of the day" do
    result = query(spaces_query, user.id, {date: date.to_s})
    expect(result[:errors]).to be_nil
    spaces = result[:data][:spaces]

    expect(spaces.map { |s| [s[:categoryName], s[:name]] }).to eq [
      ["Bucs", "Buc 2"],
      ["Bucs", "Buc 10"],
      ["Salas", "Sala de Control"]
    ]
    expect(spaces.map { |s| s[:inventoryPool][:id] }.uniq).to eq [pool.id]

    expect(spaces.first[:day][:closed]).to be false
    expect(free_steps(spaces.first)).to eq [
      ["09:00", 1], ["09:30", 1], ["10:00", 0], ["10:30", 0],
      ["11:00", 1], ["11:30", 1], ["12:00", 1], ["12:30", 1]
    ]
    expect(free_steps(spaces.second).map(&:second).uniq).to eq [1]
  end

  it "says nothing about who reserved" do
    result = query(spaces_query, user.id, {date: date.to_s})
    expect(result.to_json).not_to include(other_user.firstname)
    expect(result.to_json).not_to include(other_user.id)
  end

  it "shows a holiday as closed, without steps" do
    FactoryBot.create(:holiday, inventory_pool: pool, name: "Navidad",
      start_date: date.to_s, end_date: date.to_s)

    day = query(spaces_query, user.id, {date: date.to_s})[:data][:spaces].first[:day]
    expect(day).to eq({closed: true, closedInfo: "Navidad", steps: []})
  end

  it "shows a day of the week the pool doesn't open as closed" do
    pool.workday.update(date.strftime("%A").downcase.to_sym => false)

    day = query(spaces_query, user.id, {date: date.to_s})[:data][:spaces].first[:day]
    expect(day[:closed]).to be true
    expect(day[:steps]).to eq []
  end

  it "has no steps for past days" do
    day = query(spaces_query, user.id, {date: (Date.today - 1.day).to_s})[:data][:spaces].first[:day]
    expect(day[:steps]).to eq []
  end

  context "hasSpaces" do
    let(:has_spaces) { "{ currentUser { user { hasSpaces } } }" }

    it "is true for a user who may reserve a space" do
      expect(query(has_spaces, user.id)[:data][:currentUser][:user][:hasSpaces]).to be true
    end

    it "is false for a user without access to the pool of the spaces" do
      stranger = FactoryBot.create(:user)
      expect(query(has_spaces, stranger.id)[:data][:currentUser][:user][:hasSpaces]).to be false
      expect(query(spaces_query, stranger.id, {date: date.to_s})[:data][:spaces]).to eq []
    end
  end
end
